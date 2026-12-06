//! Drives the real server with a phone-side client built from relay-core,
//! the same calls the Android app makes over JNI.

use std::sync::Arc;
use std::time::Duration;

use futures_util::{SinkExt, StreamExt};
use relay_core::crypto::{HandshakeKeys, KeyPair, Role, Session, code_psk, to_array, transcript};
use relay_core::protocol::*;
use relay_core::{b64, unb64};
use relay_store::Store;
use tokio::net::TcpStream;
use tokio::sync::mpsc::UnboundedReceiver;
use tokio_tungstenite::tungstenite::Message;
use tokio_tungstenite::{MaybeTlsStream, WebSocketStream};
use x25519_dalek::PublicKey;

use crate::{Link, LinkEvent};

type Ws = WebSocketStream<MaybeTlsStream<TcpStream>>;

struct Phone {
    id: String,
    keys: KeyPair,
}

fn phone(id: &str) -> Phone {
    Phone {
        id: id.into(),
        keys: KeyPair::generate(),
    }
}

async fn start() -> (Arc<Link>, u16, UnboundedReceiver<LinkEvent>) {
    let (tx, rx) = tokio::sync::mpsc::unbounded_channel();
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let port = listener.local_addr().unwrap().port();
    let features: Vec<Arc<dyn relay_feature::Feature>> =
        vec![Arc::new(relay_feature_battery_stub::Battery)];
    let link = Link::new(
        Arc::new(Store::memory().unwrap()),
        port,
        "Test PC".into(),
        crate::MDNS_SERVICE_DEV,
        features,
        tx,
    )
    .unwrap();
    tokio::spawn(crate::server::serve(link.clone(), listener));
    (link, port, rx)
}

/// Stand-in for the battery feature crate (which depends on this one's sibling, not on link).
mod relay_feature_battery_stub {
    use relay_core::protocol::Frame;
    use relay_feature::{Ctx, Feature};
    pub struct Battery;
    impl Feature for Battery {
        fn cap(&self) -> &'static str {
            "battery"
        }
        fn handle(&self, ctx: &Ctx, f: &Frame) {
            ctx.emit("battery", f.b.clone());
        }
        fn binary_kind(&self) -> Option<u8> {
            Some(9)
        }
        /// Echoes the chunk back, one byte further on, so a test sees both directions.
        fn handle_binary(&self, ctx: &Ctx, h: relay_core::protocol::BinHeader, payload: &[u8]) {
            ctx.emit(
                "battery",
                serde_json::json!({ "bin": h.offset, "len": payload.len() }),
            );
            ctx.send_bin(
                relay_core::protocol::BinHeader {
                    offset: h.offset + 1,
                    ..h
                },
                payload,
            );
        }
    }
}

/// Returns the open session, or the server's reject reason.
async fn connect(
    port: u16,
    p: &Phone,
    mode: HelloMode,
    psk: [u8; 32],
    host_pk: &PublicKey,
) -> Result<(Ws, Session), String> {
    let tls = tokio_tungstenite::Connector::Rustls(crate::tls::trust_all_client());
    let (mut ws, _) = tokio_tungstenite::connect_async_tls_with_config(
        format!("wss://127.0.0.1:{port}/ws"),
        None,
        false,
        Some(tls),
    )
    .await
    .unwrap();
    let eph = KeyPair::generate();
    let ch = serde_json::to_string(&ClientHello {
        v: PROTOCOL_VERSION,
        mode,
        device_id: p.id.clone(),
        device_name: "Test phone".into(),
        static_pk: b64(p.keys.public.as_bytes()),
        eph_pk: b64(eph.public.as_bytes()),
    })
    .unwrap();
    ws.send(Message::Text(ch.clone())).await.unwrap();
    let Some(Ok(Message::Text(sh))) = ws.next().await else {
        panic!("no server hello")
    };
    let host_eph = match serde_json::from_str::<ServerHello>(&sh).unwrap() {
        ServerHello::Accept { eph_pk, .. } => {
            PublicKey::from(to_array(&unb64(&eph_pk).unwrap()).unwrap())
        }
        ServerHello::Reject { reason } => return Err(format!("{reason:?}")),
    };
    let tr = transcript(ch.as_bytes(), sh.as_bytes());
    let mut s = Session::derive(
        Role::Client,
        HandshakeKeys {
            local_static: &p.keys.secret,
            local_eph: &eph.secret,
            remote_static: host_pk,
            remote_eph: &host_eph,
            psk: &psk,
            transcript: &tr,
        },
    );
    let hello = Hello {
        proto: PROTOCOL_VERSION,
        app: "test".into(),
        os: "android-16".into(),
        caps: vec!["battery".into()],
    };
    let f = Frame::new(t::HELLO, serde_json::to_value(hello).unwrap());
    ws.send(Message::Binary(s.seal(&f.to_bytes()).unwrap()))
        .await
        .unwrap();
    Ok((ws, s))
}

async fn next_frame(ws: &mut Ws, s: &mut Session) -> Option<Frame> {
    loop {
        match tokio::time::timeout(Duration::from_secs(5), ws.next())
            .await
            .ok()??
        {
            Ok(Message::Binary(b)) => return serde_json::from_slice(&s.open(&b).ok()?).ok(),
            Ok(Message::Close(_)) | Err(_) => return None,
            _ => continue,
        }
    }
}

async fn send(ws: &mut Ws, s: &mut Session, f: Frame) {
    ws.send(Message::Binary(s.seal(&f.to_bytes()).unwrap()))
        .await
        .unwrap();
}

async fn wait_for(
    rx: &mut UnboundedReceiver<LinkEvent>,
    pred: impl Fn(&LinkEvent) -> bool,
) -> LinkEvent {
    loop {
        let e = tokio::time::timeout(Duration::from_secs(5), rx.recv())
            .await
            .expect("event in time")
            .expect("channel open");
        if pred(&e) {
            return e;
        }
    }
}

#[tokio::test]
async fn pair_with_code_then_resume_and_feature_dispatch() {
    let (link, port, mut rx) = start().await;
    link.start_pairing();
    let code = link.snapshot().pairing.unwrap().code;
    let p = phone("phone-1");

    let (mut ws, mut s) = connect(
        port,
        &p,
        HelloMode::PairCode,
        code_psk(&code.to_lowercase()),
        &link.keys.public,
    )
    .await
    .unwrap();
    let hello = next_frame(&mut ws, &mut s).await.unwrap();
    assert_eq!(hello.t, "hello");
    assert_eq!(hello.body::<Hello>().unwrap().caps, vec!["battery"]);
    assert!(
        matches!(wait_for(&mut rx, |e| matches!(e, LinkEvent::Paired { .. })).await, LinkEvent::Paired { ref name, .. } if name == "Test phone")
    );
    assert!(link.snapshot().pairing.is_none(), "secret is single use");

    send(
        &mut ws,
        &mut s,
        Frame::request(t::PING, 7, serde_json::json!({})),
    )
    .await;
    let pong = next_frame(&mut ws, &mut s).await.unwrap();
    assert_eq!((pong.t.as_str(), pong.re), ("pong", Some(7)));

    send(
        &mut ws,
        &mut s,
        Frame::new(
            "battery.state",
            serde_json::json!({"level": 81, "charging": false}),
        ),
    )
    .await;
    let LinkEvent::Feature(fe) = wait_for(&mut rx, |e| matches!(e, LinkEvent::Feature(_))).await
    else {
        unreachable!()
    };
    assert_eq!(
        (fe.feature, fe.data["level"].as_u64()),
        ("battery", Some(81))
    );
    assert!(link.snapshot().devices[0].online);
    drop(ws);

    // Reconnect with the pinned keys and no secret.
    let (mut ws, mut s) = connect(port, &p, HelloMode::Resume, [0; 32], &link.keys.public)
        .await
        .unwrap();
    assert_eq!(next_frame(&mut ws, &mut s).await.unwrap().t, "hello");
}

#[tokio::test]
async fn wrong_code_counts_failures_and_unknown_resume_is_refused() {
    let (link, port, _rx) = start().await;
    link.start_pairing();
    let p = phone("phone-2");
    let (mut ws, mut s) = connect(
        port,
        &p,
        HelloMode::PairCode,
        code_psk("AAAA-BBBB-CCCC"),
        &link.keys.public,
    )
    .await
    .unwrap();
    assert!(
        next_frame(&mut ws, &mut s).await.is_none(),
        "server closes on a wrong code"
    );
    tokio::time::sleep(Duration::from_millis(50)).await;
    assert_eq!(link.snapshot().pairing.unwrap().failures, 1);
    assert_eq!(
        connect(
            port,
            &phone("stranger"),
            HelloMode::Resume,
            [0; 32],
            &link.keys.public
        )
        .await
        .err()
        .as_deref(),
        Some("Unknown")
    );
}

#[tokio::test]
async fn forget_revokes_and_pause_refuses() {
    let (link, port, _rx) = start().await;
    link.start_pairing();
    let code = link.snapshot().pairing.unwrap().code;
    let p = phone("phone-3");
    let (mut ws, mut s) = connect(
        port,
        &p,
        HelloMode::PairCode,
        code_psk(&code),
        &link.keys.public,
    )
    .await
    .unwrap();
    next_frame(&mut ws, &mut s).await.unwrap();
    link.forget("phone-3").unwrap();
    assert_eq!(next_frame(&mut ws, &mut s).await.unwrap().t, "revoked");

    link.set_enabled(false).unwrap();
    assert_eq!(
        connect(port, &p, HelloMode::Resume, [0; 32], &link.keys.public)
            .await
            .err()
            .as_deref(),
        Some("Paused")
    );
    assert_eq!(
        connect(
            port,
            &phone("x"),
            HelloMode::PairCode,
            [0; 32],
            &link.keys.public
        )
        .await
        .err()
        .as_deref(),
        Some("Paused")
    );
}

#[tokio::test]
async fn ping_both_ways_and_wake_probe() {
    let (link, port, mut rx) = start().await;
    link.start_pairing();
    let code = link.snapshot().pairing.unwrap().code;
    let p = phone("phone-ping");
    let (mut ws, mut s) = connect(
        port,
        &p,
        HelloMode::PairCode,
        code_psk(&code),
        &link.keys.public,
    )
    .await
    .unwrap();
    next_frame(&mut ws, &mut s).await.unwrap();

    // Phone sends a user ping -> desktop replies pong AND emits LinkEvent::Pinged.
    send(
        &mut ws,
        &mut s,
        Frame::request(t::PING, 11, serde_json::json!({ "user": true })),
    )
    .await;
    let pong = next_frame(&mut ws, &mut s).await.unwrap();
    assert_eq!((pong.t.as_str(), pong.re), ("pong", Some(11)));
    let ev = wait_for(&mut rx, |e| matches!(e, LinkEvent::Pinged { .. })).await;
    assert_eq!(
        ev,
        LinkEvent::Pinged {
            device_id: "phone-ping".into(),
            name: "Test phone".into(),
        }
    );

    // Desktop sends a user ping -> phone receives it and replies pong -> LinkEvent::Pong.
    let req_id = link.ping("phone-ping", true).unwrap();
    let incoming = next_frame(&mut ws, &mut s).await.unwrap();
    assert_eq!(incoming.t, t::PING);
    assert_eq!(incoming.id, Some(req_id));
    assert_eq!(incoming.b["user"], true);
    send(
        &mut ws,
        &mut s,
        Frame {
            re: Some(req_id),
            ..Frame::new(t::PONG, serde_json::json!({}))
        },
    )
    .await;
    let ev = wait_for(&mut rx, |e| matches!(e, LinkEvent::Pong { .. })).await;
    assert_eq!(
        ev,
        LinkEvent::Pong {
            device_id: "phone-ping".into(),
            id: req_id,
        }
    );

    // Wake from sleep sends a non-user liveness ping to live sessions.
    link.on_wake();
    let probe = next_frame(&mut ws, &mut s).await.unwrap();
    assert_eq!(probe.t, t::PING);
    assert!(probe.b.get("user").is_none());
}

#[tokio::test]
async fn binary_chunks_are_sealed_and_routed_by_kind() {
    let (link, port, mut rx) = start().await;
    link.start_pairing();
    let code = link.snapshot().pairing.unwrap().code;
    let p = phone("phone-bin");
    let (mut ws, mut s) = connect(
        port,
        &p,
        HelloMode::PairCode,
        code_psk(&code),
        &link.keys.public,
    )
    .await
    .unwrap();
    next_frame(&mut ws, &mut s).await.unwrap();

    let h = BinHeader {
        kind: 9,
        xfer: [7; 16],
        offset: 41,
    };
    ws.send(Message::Binary(s.seal(&h.encode(b"chunk")).unwrap()))
        .await
        .unwrap();
    let LinkEvent::Feature(fe) = wait_for(&mut rx, |e| matches!(e, LinkEvent::Feature(_))).await
    else {
        unreachable!()
    };
    assert_eq!(
        (fe.data["bin"].as_u64(), fe.data["len"].as_u64()),
        (Some(41), Some(5))
    );

    let echo = loop {
        if let Some(Ok(Message::Binary(b))) = ws.next().await {
            break s.open(&b).unwrap();
        }
    };
    let (back, payload) = BinHeader::decode(&echo).unwrap();
    assert_eq!(
        (back.kind, back.xfer, back.offset, payload),
        (9, [7; 16], 42, &b"chunk"[..])
    );

    // An unclaimed kind is ignored and the link stays up.
    let other = BinHeader { kind: 200, ..h };
    ws.send(Message::Binary(s.seal(&other.encode(b"x")).unwrap()))
        .await
        .unwrap();
    send(
        &mut ws,
        &mut s,
        Frame::request(t::PING, 3, serde_json::json!({})),
    )
    .await;
    assert_eq!(next_frame(&mut ws, &mut s).await.unwrap().re, Some(3));
}
