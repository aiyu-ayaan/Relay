//! The phone-facing WebSocket: handshake, then encrypted frames (Switchboard
//! `server.rs`, reshaped for Relay's frames and feature dispatch).

use std::net::SocketAddr;
use std::sync::Arc;
use std::time::Duration;

use anyhow::{Context, Result, anyhow, bail};
use axum::Router;
use axum::extract::ws::{Message, WebSocket, WebSocketUpgrade};
use axum::extract::{ConnectInfo, State};
use axum::response::IntoResponse;
use axum::routing::get;
use relay_core::crypto::{HandshakeKeys, KeyPair, Role, Session, to_array, transcript};
use relay_core::protocol::{
    BinHeader, ClientHello, Frame, Hello, HelloMode, PROTOCOL_VERSION, RejectReason, ServerHello, t,
};
use relay_core::{b64, fingerprint, unb64};
use relay_feature::{Ctx, namespace};
use serde_json::json;
use tokio::sync::mpsc;
use tokio::time::timeout;
use tower::Service;
use x25519_dalek::PublicKey;

use crate::{Link, LinkEvent};

const HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(10);
/// The phone's OkHttp pings every 30 s; well past two missed pings means it is gone.
const IDLE_TIMEOUT: Duration = Duration::from_secs(75);

pub fn router(link: Arc<Link>) -> Router {
    Router::new()
        .route("/ws", get(ws))
        .route("/info", get(info))
        .with_state(link)
}

/// Serves `wss://` and `https://` on one port; plain connections are not accepted.
#[cfg(test)]
pub async fn serve(link: Arc<Link>, listener: tokio::net::TcpListener) -> Result<()> {
    let tls = crate::tls::acceptor()?;
    let (_tx, rx) = tokio::sync::watch::channel(false);
    serve_with_shutdown(link, listener, tls, rx).await
}

/// Serves `wss://` and `https://` until `shutdown` becomes `true` (or its sender drops).
pub async fn serve_with_shutdown(
    link: Arc<Link>,
    listener: tokio::net::TcpListener,
    tls: tokio_rustls::TlsAcceptor,
    mut shutdown: tokio::sync::watch::Receiver<bool>,
) -> Result<()> {
    let router = router(link);
    loop {
        if *shutdown.borrow() {
            break;
        }
        let (tcp, peer) = tokio::select! {
            res = listener.accept() => match res {
                Ok(c) => c,
                Err(e) => {
                    tracing::warn!("accept: {e}");
                    tokio::select! {
                        () = tokio::time::sleep(Duration::from_millis(100)) => continue,
                        res = shutdown.changed() => {
                            if res.is_err() || *shutdown.borrow() {
                                break;
                            }
                            continue;
                        }
                    }
                }
            },
            res = shutdown.changed() => {
                if res.is_err() || *shutdown.borrow() {
                    break;
                }
                continue;
            }
        };
        let _ = tcp.set_nodelay(true);
        let tls = tls.clone();
        let router = router.clone().layer(axum::Extension(ConnectInfo(peer)));
        tokio::spawn(async move {
            let Ok(Ok(stream)) = timeout(HANDSHAKE_TIMEOUT, tls.accept(tcp)).await else {
                return;
            };
            let svc =
                hyper::service::service_fn(move |req: hyper::Request<hyper::body::Incoming>| {
                    let mut router = router.clone();
                    async move { router.call(req).await }
                });
            let conn = hyper::server::conn::http1::Builder::new()
                .serve_connection(hyper_util::rt::TokioIo::new(stream), svc)
                .with_upgrades();
            if let Err(e) = conn.await {
                tracing::debug!("{peer}: {e}");
            }
        });
    }
    Ok(())
}

/// Unauthenticated probe: lets a phone confirm an address is this desktop and
/// learn its key for typed-code pairing when mDNS is unavailable (adb reverse,
/// some routers). A forged key cannot pair: the code is mixed into the keys.
async fn info(State(link): State<Arc<Link>>) -> impl IntoResponse {
    axum::Json(
        json!({ "id": link.host_id, "n": link.name(), "k": link.pk_b64(), "v": PROTOCOL_VERSION }),
    )
}

async fn ws(
    State(link): State<Arc<Link>>,
    ConnectInfo(peer): ConnectInfo<SocketAddr>,
    up: WebSocketUpgrade,
) -> impl IntoResponse {
    up.max_message_size(1 << 20)
        .on_upgrade(move |sock| async move {
            if let Err(e) = connection(link, sock).await {
                tracing::info!("{peer}: {e:#}");
            }
        })
}

async fn recv_text(sock: &mut WebSocket) -> Result<String> {
    match timeout(HANDSHAKE_TIMEOUT, sock.recv()).await {
        Ok(Some(Ok(Message::Text(t)))) => Ok(t),
        Ok(_) => bail!("expected a hello"),
        Err(_) => bail!("handshake timed out"),
    }
}

async fn recv_binary(sock: &mut WebSocket) -> Result<Vec<u8>> {
    match timeout(HANDSHAKE_TIMEOUT, sock.recv()).await {
        Ok(Some(Ok(Message::Binary(b)))) => Ok(b),
        Ok(_) => bail!("expected an encrypted frame"),
        Err(_) => bail!("handshake timed out"),
    }
}

async fn reject(sock: &mut WebSocket, reason: RejectReason) -> Result<()> {
    let _ = sock
        .send(Message::Text(serde_json::to_string(
            &ServerHello::Reject { reason },
        )?))
        .await;
    let _ = sock.send(Message::Close(None)).await;
    bail!("rejected: {reason:?}")
}

async fn send(sock: &mut WebSocket, sess: &mut Session, f: &Frame) -> Result<()> {
    let frame = sess.seal(&f.to_bytes())?;
    sock.send(Message::Binary(frame)).await.context("send")
}

fn key(s: &str) -> Option<PublicKey> {
    unb64(s)
        .and_then(|b| to_array(&b).ok())
        .map(PublicKey::from)
}

/// Device names come from the peer: keep printable characters, at most 64.
fn clean_name(s: &str) -> String {
    let n: String = s.chars().filter(|c| !c.is_control()).take(64).collect();
    let n = n.trim();
    if n.is_empty() {
        "Phone".into()
    } else {
        n.into()
    }
}

async fn connection(link: Arc<Link>, mut sock: WebSocket) -> Result<()> {
    // 1. ClientHello, plaintext inside TLS.
    let ch_text = recv_text(&mut sock).await?;
    let Ok(hello) = serde_json::from_str::<ClientHello>(&ch_text) else {
        return reject(&mut sock, RejectReason::Malformed).await;
    };
    if hello.v != PROTOCOL_VERSION {
        return reject(&mut sock, RejectReason::Version).await;
    }
    if !link.enabled() {
        return reject(&mut sock, RejectReason::Paused).await;
    }
    let (Some(phone_static), Some(phone_eph)) = (key(&hello.static_pk), key(&hello.eph_pk)) else {
        return reject(&mut sock, RejectReason::Malformed).await;
    };
    let name = clean_name(&hello.device_name);
    let pairing = hello.mode != HelloMode::Resume;

    let psk = match hello.mode {
        HelloMode::Resume => match link.store.device(&hello.device_id)? {
            Some(d) if d.static_pk == *phone_static.as_bytes() => [0u8; 32],
            _ => return reject(&mut sock, RejectReason::Unknown).await,
        },
        mode => {
            let psk = link
                .pairing
                .lock()
                .unwrap()
                .as_ref()
                .filter(|p| p.live())
                .map(|p| match mode {
                    HelloMode::PairQr => p.token,
                    _ => p.code_psk(),
                });
            match psk {
                Some(psk) => psk,
                None => return reject(&mut sock, RejectReason::NotPairing).await,
            }
        }
    };

    // 2. ServerHello with our ephemeral key, then derive.
    let eph = KeyPair::generate();
    let sh_text = serde_json::to_string(&ServerHello::Accept {
        v: PROTOCOL_VERSION,
        host_id: link.host_id.clone(),
        host_name: link.name(),
        eph_pk: b64(eph.public.as_bytes()),
    })?;
    sock.send(Message::Text(sh_text.clone())).await?;
    let tr = transcript(ch_text.as_bytes(), sh_text.as_bytes());
    let mut sess = Session::derive(
        Role::Host,
        HandshakeKeys {
            local_static: &link.keys.secret,
            local_eph: &eph.secret,
            remote_static: &phone_static,
            remote_eph: &phone_eph,
            psk: &psk,
            transcript: &tr,
        },
    );
    drop(eph);

    // 3. The phone's first frame must decrypt to `hello`: proves the secret.
    let first = recv_binary(&mut sock).await?;
    let phone_hello = sess
        .open(&first)
        .ok()
        .and_then(|pt| serde_json::from_slice::<Frame>(&pt).ok())
        .filter(|f| f.t == t::HELLO)
        .and_then(|f| f.body::<Hello>());
    let Some(phone_hello) = phone_hello else {
        if pairing {
            let failures = {
                let mut p = link.pairing.lock().unwrap();
                p.as_mut().map(|p| {
                    p.failures += 1;
                    p.failures
                })
            };
            let _ = link.events.send(LinkEvent::PairFailed {
                name: name.clone(),
                failures: failures.unwrap_or(0),
            });
            let _ = link.events.send(LinkEvent::Changed);
        }
        let _ = sock.send(Message::Close(None)).await;
        return Err(anyhow!("wrong pairing secret or key from {name}"));
    };
    if phone_hello.proto != PROTOCOL_VERSION {
        send(
            &mut sock,
            &mut sess,
            &Frame::err(0, "proto", "protocol version mismatch"),
        )
        .await?;
        bail!("phone speaks protocol {}", phone_hello.proto);
    }

    if pairing {
        link.store
            .add_device(&hello.device_id, &name, phone_static.as_bytes())?;
        link.cancel_pairing();
        let _ = link.events.send(LinkEvent::Paired {
            id: hello.device_id.clone(),
            name: name.clone(),
            fingerprint: fingerprint(phone_static.as_bytes()),
        });
        tracing::info!("paired {name}");
    } else {
        link.store.touch(&hello.device_id, &name)?;
    }

    let our = Hello {
        proto: PROTOCOL_VERSION,
        app: link.app_version.clone(),
        os: link.os.clone(),
        caps: link.caps(),
    };
    send(
        &mut sock,
        &mut sess,
        &Frame::new(t::HELLO, serde_json::to_value(&our)?),
    )
    .await?;

    let (tx, mut rx) = mpsc::unbounded_channel::<Frame>();
    let (bin_tx, mut bin_rx) = mpsc::unbounded_channel::<Vec<u8>>();
    let conn_id = link.register(&hello.device_id, &phone_hello.os, tx.clone());
    let ctx = Ctx {
        device_id: hello.device_id.clone(),
        out: tx,
        bin: bin_tx,
        events: link.feature_events.clone(),
    };
    // Only features both sides announced take part (doc 05 §4).
    let active: Vec<_> = link
        .features
        .iter()
        .filter(|f| phone_hello.caps.iter().any(|c| c == f.cap()))
        .cloned()
        .collect();
    for f in &active {
        f.connected(&ctx);
    }

    let result = session(
        &link,
        &mut sock,
        &mut sess,
        &ctx,
        &name,
        &active,
        &mut rx,
        &mut bin_rx,
    )
    .await;

    for f in &active {
        f.disconnected(&hello.device_id);
    }
    link.unregister(conn_id);
    let _ = link.store.touch(&hello.device_id, &name);
    result
}

#[allow(clippy::too_many_arguments)] // one connection's state, passed down once
async fn session(
    link: &Arc<Link>,
    sock: &mut WebSocket,
    sess: &mut Session,
    ctx: &Ctx,
    device_name: &str,
    active: &[Arc<dyn relay_feature::Feature>],
    rx: &mut mpsc::UnboundedReceiver<Frame>,
    bin_rx: &mut mpsc::UnboundedReceiver<Vec<u8>>,
) -> Result<()> {
    loop {
        tokio::select! {
            msg = timeout(IDLE_TIMEOUT, sock.recv()) => {
                let frame = match msg {
                    Ok(Some(Ok(Message::Binary(b)))) => b,
                    Ok(Some(Ok(Message::Ping(_) | Message::Pong(_)))) => continue,
                    Ok(Some(Ok(Message::Close(_)) | Err(_)) | None) => return Ok(()),
                    Ok(Some(Ok(Message::Text(_)))) => bail!("plaintext after handshake"),
                    Err(_) => bail!("idle timeout"),
                };
                let pt = sess.open(&frame).map_err(|_| anyhow!("frame failed authentication"))?;
                // A frame is JSON; anything else is a binary chunk (doc 05 §3), already authenticated.
                if pt.first() != Some(&b'{') {
                    if let Some((h, payload)) = BinHeader::decode(&pt)
                        && let Some(feat) = active.iter().find(|f| f.binary_kind() == Some(h.kind))
                    {
                        feat.handle_binary(ctx, h, payload);
                    }
                    continue;
                }
                let Ok(f) = serde_json::from_slice::<Frame>(&pt) else {
                    continue;
                };
                match f.t.as_str() {
                    t::PING => {
                        if let Some(id) = f.id {
                            send(
                                sock,
                                sess,
                                &Frame {
                                    re: Some(id),
                                    ..Frame::new(t::PONG, json!({}))
                                },
                            )
                            .await?;
                        }
                        if f.b.get("user").and_then(|v| v.as_bool()) == Some(true) {
                            let _ = link.events.send(LinkEvent::Pinged {
                                device_id: ctx.device_id.clone(),
                                name: device_name.to_owned(),
                            });
                        }
                    }
                    t::PONG => {
                        if let Some(id) = f.re {
                            let _ = link.events.send(LinkEvent::Pong {
                                device_id: ctx.device_id.clone(),
                                id,
                            });
                        }
                    }
                    t::UNPAIR => {
                        link.forget(&ctx.device_id)?;
                        if let Some(id) = f.id { send(sock, sess, &Frame::ok(id, json!({}))).await?; }
                        // forget() queued `revoked`; the next turn sends it and closes.
                    }
                    other => {
                        let ns = namespace(other);
                        match active.iter().find(|feat| feat.cap() == ns) {
                            Some(feat) => feat.handle(ctx, &f),
                            None => if let Some(id) = f.id { send(sock, sess, &Frame::err(id, "unsupported", other)).await? },
                        }
                    }
                }
            }
            Some(chunk) = bin_rx.recv() => {
                let sealed = sess.seal(&chunk)?;
                sock.send(Message::Binary(sealed)).await.context("send chunk")?;
            }
            Some(out) = rx.recv() => {
                let closing = out.t == t::REVOKED || out.t == t::PAUSED;
                send(sock, sess, &out).await?;
                if closing {
                    let _ = sock.send(Message::Close(None)).await;
                    return Ok(());
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    #[test]
    fn names_are_cleaned() {
        assert_eq!(super::clean_name("  Pixel\u{0007} 9 "), "Pixel 9");
        assert_eq!(super::clean_name("\n"), "Phone");
        assert_eq!(super::clean_name(&"x".repeat(100)).len(), 64);
    }
}
