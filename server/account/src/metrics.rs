use std::fmt::Write as _;
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::Instant;

#[derive(Debug)]
pub struct Metrics {
    started_at: Instant,
    http_total: AtomicU64,
    http_2xx: AtomicU64,
    http_4xx: AtomicU64,
    http_5xx: AtomicU64,
    ai_ok: AtomicU64,
    ai_quota_exceeded: AtomicU64,
    ai_rate_limited: AtomicU64,
    ai_upstream_error: AtomicU64,
    ai_input_tokens: AtomicU64,
    ai_output_tokens: AtomicU64,
    ai_cached_input_tokens: AtomicU64,
}

impl Default for Metrics {
    fn default() -> Self {
        Self::new()
    }
}

impl Metrics {
    pub fn new() -> Self {
        Self {
            started_at: Instant::now(),
            http_total: AtomicU64::new(0),
            http_2xx: AtomicU64::new(0),
            http_4xx: AtomicU64::new(0),
            http_5xx: AtomicU64::new(0),
            ai_ok: AtomicU64::new(0),
            ai_quota_exceeded: AtomicU64::new(0),
            ai_rate_limited: AtomicU64::new(0),
            ai_upstream_error: AtomicU64::new(0),
            ai_input_tokens: AtomicU64::new(0),
            ai_output_tokens: AtomicU64::new(0),
            ai_cached_input_tokens: AtomicU64::new(0),
        }
    }

    pub fn record_http(&self, status: u16) {
        self.http_total.fetch_add(1, Ordering::Relaxed);
        if (200..300).contains(&status) {
            self.http_2xx.fetch_add(1, Ordering::Relaxed);
        } else if (400..500).contains(&status) {
            self.http_4xx.fetch_add(1, Ordering::Relaxed);
        } else if status >= 500 {
            self.http_5xx.fetch_add(1, Ordering::Relaxed);
        }
    }

    pub fn inc_ai_ok(&self) {
        self.ai_ok.fetch_add(1, Ordering::Relaxed);
    }

    pub fn inc_ai_quota_exceeded(&self) {
        self.ai_quota_exceeded.fetch_add(1, Ordering::Relaxed);
    }

    pub fn inc_ai_rate_limited(&self) {
        self.ai_rate_limited.fetch_add(1, Ordering::Relaxed);
    }

    pub fn inc_ai_upstream_error(&self) {
        self.ai_upstream_error.fetch_add(1, Ordering::Relaxed);
    }

    pub fn record_ai_tokens(&self, input: u64, output: u64, cached_input: u64) {
        self.ai_input_tokens.fetch_add(input, Ordering::Relaxed);
        self.ai_output_tokens.fetch_add(output, Ordering::Relaxed);
        self.ai_cached_input_tokens
            .fetch_add(cached_input, Ordering::Relaxed);
    }

    pub fn render_prometheus(&self, ws_active: usize) -> String {
        let mut out = String::with_capacity(1024);
        let _ = writeln!(
            out,
            "# HELP norvel_uptime_seconds Process uptime in seconds.\n# TYPE norvel_uptime_seconds gauge\nnorvel_uptime_seconds {}\n\
             # HELP norvel_ws_active_connections Active realtime WebSocket connections.\n# TYPE norvel_ws_active_connections gauge\nnorvel_ws_active_connections {}\n\
             # HELP norvel_http_requests_total Total HTTP requests handled.\n# TYPE norvel_http_requests_total counter\nnorvel_http_requests_total {}\n\
             # HELP norvel_http_responses_total HTTP responses grouped by status class.\n# TYPE norvel_http_responses_total counter\nnorvel_http_responses_total{{class=\"2xx\"}} {}\nnorvel_http_responses_total{{class=\"4xx\"}} {}\nnorvel_http_responses_total{{class=\"5xx\"}} {}\n\
             # HELP norvel_ai_requests_total Managed AI gateway requests by outcome.\n# TYPE norvel_ai_requests_total counter\nnorvel_ai_requests_total{{outcome=\"ok\"}} {}\nnorvel_ai_requests_total{{outcome=\"quota_exceeded\"}} {}\nnorvel_ai_requests_total{{outcome=\"rate_limited\"}} {}\nnorvel_ai_requests_total{{outcome=\"upstream_error\"}} {}\n\
             # HELP norvel_ai_tokens_total Total tokens processed by the managed AI gateway.\n# TYPE norvel_ai_tokens_total counter\nnorvel_ai_tokens_total{{kind=\"input\"}} {}\nnorvel_ai_tokens_total{{kind=\"output\"}} {}\nnorvel_ai_tokens_total{{kind=\"cached_input\"}} {}",
            self.started_at.elapsed().as_secs(),
            ws_active,
            self.http_total.load(Ordering::Relaxed),
            self.http_2xx.load(Ordering::Relaxed),
            self.http_4xx.load(Ordering::Relaxed),
            self.http_5xx.load(Ordering::Relaxed),
            self.ai_ok.load(Ordering::Relaxed),
            self.ai_quota_exceeded.load(Ordering::Relaxed),
            self.ai_rate_limited.load(Ordering::Relaxed),
            self.ai_upstream_error.load(Ordering::Relaxed),
            self.ai_input_tokens.load(Ordering::Relaxed),
            self.ai_output_tokens.load(Ordering::Relaxed),
            self.ai_cached_input_tokens.load(Ordering::Relaxed),
        );
        out
    }
}
