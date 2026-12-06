//! Sleep/wake watcher (doc 09 §2): listens for logind `PrepareForSleep(false)`
//! on Linux over the system D-Bus with zero polling.

use tokio::sync::mpsc::UnboundedSender;

use crate::UiCommand;

#[cfg(target_os = "linux")]
pub fn spawn(tx: UnboundedSender<UiCommand>) {
    tokio::spawn(async move {
        if let Err(e) = watch(tx).await {
            tracing::debug!("sleep/wake watcher unavailable: {e:#}");
        }
    });
}

#[cfg(target_os = "linux")]
async fn watch(tx: UnboundedSender<UiCommand>) -> anyhow::Result<()> {
    use futures_util::StreamExt;

    let conn = zbus::Connection::system().await?;
    let proxy = zbus::Proxy::new(
        &conn,
        "org.freedesktop.login1",
        "/org/freedesktop/login1",
        "org.freedesktop.login1.Manager",
    )
    .await?;
    let mut stream = proxy.receive_signal("PrepareForSleep").await?;
    tracing::debug!("watching logind PrepareForSleep");
    while let Some(msg) = stream.next().await {
        if let Ok(false) = msg.body().deserialize::<bool>() {
            tracing::info!("system woke from sleep; re-announcing Relay");
            if tx.send(UiCommand::Wake).is_err() {
                break;
            }
        }
    }
    Ok(())
}

// shortcut: Windows WM_POWERBROADCAST resume hook lands with the Windows port.
#[cfg(not(target_os = "linux"))]
pub fn spawn(_tx: UnboundedSender<UiCommand>) {}
