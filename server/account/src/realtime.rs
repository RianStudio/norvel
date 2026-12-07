use axum::extract::ws::{Message, WebSocket, WebSocketUpgrade};
use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tokio::sync::{Semaphore, mpsc};
use tokio::time::{sleep, timeout};
use uuid::Uuid;

#[derive(Default)]
pub struct Routes(Mutex<HashMap<Uuid, mpsc::Sender<()>>>);

impl Routes {
    pub fn wake(&self, route: Uuid) {
        if let Some(sender) = self.0.lock().expect("realtime routes lock poisoned").get(&route) {
            let _ = sender.try_send(());
        }
    }
}

#[derive(Clone)]
pub struct RealtimeHub {
    routes: Arc<Routes>,
    slots: Arc<Semaphore>,
}

impl Default for RealtimeHub {
    fn default() -> Self {
        Self::new()
    }
}

impl RealtimeHub {
    pub fn new() -> Self {
        Self::with_capacity(1024)
    }

    pub fn with_capacity(max_conns: usize) -> Self {
        Self {
            routes: Arc::new(Routes::default()),
            slots: Arc::new(Semaphore::new(max_conns.max(1))),
        }
    }

    pub fn wake(&self, route: Uuid) {
        self.routes.wake(route);
    }

    pub fn active_connections(&self) -> usize {
        self.routes
            .0
            .lock()
            .expect("realtime routes lock poisoned")
            .len()
    }

    pub fn try_acquire_slot(&self) -> Option<tokio::sync::OwnedSemaphorePermit> {
        self.slots.clone().try_acquire_owned().ok()
    }

    pub fn upgrade(
        &self,
        ws: WebSocketUpgrade,
        slot: tokio::sync::OwnedSemaphorePermit,
        route: Uuid,
        signal: &'static str,
    ) -> axum::response::Response {
        let routes = self.routes.clone();
        ws.read_buffer_size(1024)
            .max_message_size(128)
            .max_frame_size(128)
            .write_buffer_size(0)
            .max_write_buffer_size(1024)
            .on_upgrade(move |socket| async move {
                let _slot = slot;
                listen(socket, routes, route, signal).await;
            })
    }
}

async fn listen(mut socket: WebSocket, routes: Arc<Routes>, lease: Uuid, signal: &'static str) {
    let (sender, mut signals) = mpsc::channel(1);
    let handle = sender.downgrade();
    routes.0.lock().expect("realtime routes lock poisoned").insert(lease, sender);
    let lifetime = sleep(Duration::from_secs(300));
    tokio::pin!(lifetime);
    // Fetch once immediately after attaching to cover any exchange queued during handshake.
    routes.wake(lease);
    loop {
        tokio::select! {
            _ = &mut lifetime => break,
            received = signals.recv() => {
                if received.is_none() || !matches!(
                    timeout(Duration::from_secs(3), socket.send(Message::Text(signal.into()))).await,
                    Ok(Ok(()))
                ) {
                    break;
                }
            }
            frame = socket.recv() => match frame {
                Some(Ok(Message::Ping(_) | Message::Pong(_))) => (),
                _ => break,
            }
        }
    }
    let mut active = routes.0.lock().expect("realtime routes lock poisoned");
    if handle.upgrade().is_some_and(|old| {
        active
            .get(&lease)
            .is_some_and(|current| current.same_channel(&old))
    }) {
        active.remove(&lease);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn repeated_notifications_coalesce_and_other_routes_stay_idle() {
        let hub = RealtimeHub::new();
        let lease = Uuid::from_u128(1);
        let (sender, mut rx) = mpsc::channel(1);
        hub.routes.0.lock().unwrap().insert(lease, sender);
        hub.wake(Uuid::from_u128(2));
        assert!(rx.try_recv().is_err());
        hub.wake(lease);
        hub.wake(lease);
        assert!(rx.try_recv().is_ok());
        assert!(rx.try_recv().is_err());
    }
}
