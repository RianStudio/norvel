use crate::ai_gateway::AiGateway;
use crate::cache::memory::{
    LocalWakeBus, MemoryExchangeStore, MemoryRateLimiter, MemoryReviewSignalStore,
};
use crate::cache::redis::RedisBackend;
use crate::cache::{ExchangeBackend, RateLimiterBackend, ReviewSignalBackend, WakeBus};
use crate::config::AccountConfig;
use crate::metrics::Metrics;
use crate::push_wake::{FcmServiceAccount, PushWakeSender, ReqwestPushClient};
use crate::realtime::RealtimeHub;
use crate::store::AccountStore;
use crate::store::memory::MemoryStore;
use crate::store::postgres::PostgresStore;
use std::sync::Arc;

#[derive(Clone)]
pub struct AppState {
    pub config: AccountConfig,
    pub db: Arc<dyn AccountStore>,
    pub rate_limiter: Arc<dyn RateLimiterBackend>,
    pub exchanges: Arc<dyn ExchangeBackend>,
    pub review_signals: Arc<dyn ReviewSignalBackend>,
    pub wake_bus: Arc<dyn WakeBus>,
    pub realtime: RealtimeHub,
    pub push_sender: Arc<PushWakeSender>,
    pub ai_gateway: Arc<AiGateway>,
    pub metrics: Arc<Metrics>,
}

impl AppState {
    pub async fn connect_production(
        config: AccountConfig,
    ) -> Result<(Self, tokio::task::JoinHandle<()>), String> {
        let store = Arc::new(
            PostgresStore::connect(
                &config.database_url,
                config.db_min_conns,
                config.db_max_conns,
            )
            .await?,
        );
        let redis = Arc::new(RedisBackend::connect(&config.redis_url).await?);
        let realtime = RealtimeHub::with_capacity(config.ws_max_conns);
        let wake_task = redis.spawn_wake_listener(realtime.clone());

        let state = Self {
            config,
            db: store,
            rate_limiter: redis.clone(),
            exchanges: redis.clone(),
            review_signals: redis.clone(),
            wake_bus: redis,
            realtime,
            push_sender: Arc::new(PushWakeSender::with_client(Box::new(ReqwestPushClient::new()))),
            ai_gateway: Arc::new(AiGateway::new()),
            metrics: Arc::new(Metrics::new()),
        };
        Ok((state, wake_task))
    }

    pub fn in_memory(config: AccountConfig, push_sender: Option<PushWakeSender>) -> Self {
        let store = Arc::new(MemoryStore::new());
        Self::with_memory_store(config, store, push_sender)
    }

    pub fn with_memory_store(
        config: AccountConfig,
        store: Arc<dyn AccountStore>,
        push_sender: Option<PushWakeSender>,
    ) -> Self {
        let realtime = RealtimeHub::with_capacity(config.ws_max_conns);
        let wake_bus = Arc::new(LocalWakeBus::new(realtime.clone()));
        Self {
            config,
            db: store,
            rate_limiter: Arc::new(MemoryRateLimiter::new()),
            exchanges: Arc::new(MemoryExchangeStore::new()),
            review_signals: Arc::new(MemoryReviewSignalStore::new()),
            wake_bus,
            realtime,
            push_sender: Arc::new(
                push_sender
                    .unwrap_or_else(|| PushWakeSender::with_client(Box::new(ReqwestPushClient::new()))),
            ),
            ai_gateway: Arc::new(AiGateway::new()),
            metrics: Arc::new(Metrics::new()),
        }
    }

    pub fn fcm_configured(&self) -> bool {
        self.config
            .fcm_service_account
            .as_deref()
            .and_then(FcmServiceAccount::load)
            .is_some()
    }
}
