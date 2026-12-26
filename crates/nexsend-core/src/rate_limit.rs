//! Dynamic token-bucket bandwidth QoS limiter (`AsyncBandwidthLimiter`).
//!
//! Reads configured upload/download caps (`0` = unlimited zero-overhead fast path)
//! dynamically so changes to `AppSettings` apply live to active LAN and Web Share streams.

use std::sync::{Arc, Mutex};
use std::time::Duration;
use tokio::time::Instant;

const MAX_SLICE_BYTES: u64 = 64 * 1024;
const MIN_BURST_BYTES: f64 = 64.0 * 1024.0;
const MAX_BURST_BYTES: f64 = 512.0 * 1024.0;

struct BucketState {
    tokens: f64,
    last_refill: Instant,
    initialized: bool,
}

/// Concurrency-safe async bandwidth limiter backed by virtual-scheduling token bucket pacing.
#[derive(Clone)]
pub struct AsyncBandwidthLimiter {
    rate_bytes_per_sec: Arc<dyn Fn() -> u64 + Send + Sync>,
    state: Arc<Mutex<BucketState>>,
    observer: Option<Arc<dyn Fn(u64) + Send + Sync>>,
}

impl AsyncBandwidthLimiter {
    /// Creates a limiter polling `rate_fn()` dynamically (`0` = unlimited).
    pub fn new<F>(rate_fn: F) -> Self
    where
        F: Fn() -> u64 + Send + Sync + 'static,
    {
        Self {
            rate_bytes_per_sec: Arc::new(rate_fn),
            state: Arc::new(Mutex::new(BucketState {
                tokens: 0.0,
                last_refill: Instant::now(),
                initialized: false,
            })),
            observer: None,
        }
    }

    /// Calls `observer` with the size of every chunk passed to [`Self::consume`], capped or not.
    pub fn with_observer<F>(mut self, observer: F) -> Self
    where
        F: Fn(u64) + Send + Sync + 'static,
    {
        self.observer = Some(Arc::new(observer));
        self
    }

    /// Creates a limiter with a fixed byte-per-second ceiling (`0` = unlimited).
    pub fn fixed(bytes_per_sec: u64) -> Self {
        Self::new(move || bytes_per_sec)
    }

    /// Returns the currently configured byte-per-second limit (`0` = unlimited).
    #[inline]
    pub fn current_limit_bps(&self) -> u64 {
        (self.rate_bytes_per_sec)()
    }

    /// Consumes `bytes` from the token bucket, sleeping smoothly only when a non-zero cap is active.
    pub async fn consume(&self, bytes: u64) {
        if bytes == 0 {
            return;
        }
        if let Some(observer) = &self.observer {
            observer(bytes);
        }
        let initial_rate = (self.rate_bytes_per_sec)();
        if initial_rate == 0 {
            return;
        }

        let mut remaining = bytes;
        while remaining > 0 {
            let rate = (self.rate_bytes_per_sec)();
            if rate == 0 {
                let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
                guard.tokens = 0.0;
                guard.last_refill = Instant::now();
                guard.initialized = false;
                return;
            }

            let step = remaining.min(MAX_SLICE_BYTES);
            remaining -= step;

            let wait_dur = {
                let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
                let now = Instant::now();
                let rate_f = rate as f64;
                let burst_cap = (rate_f * 0.15).clamp(MIN_BURST_BYTES.min(rate_f), MAX_BURST_BYTES);

                if !guard.initialized {
                    guard.tokens = burst_cap;
                    guard.last_refill = now;
                    guard.initialized = true;
                } else {
                    let elapsed = now.saturating_duration_since(guard.last_refill).as_secs_f64();
                    guard.tokens = (guard.tokens + elapsed * rate_f).min(burst_cap);
                    guard.last_refill = now;
                }

                guard.tokens -= step as f64;
                if guard.tokens < 0.0 {
                    let secs = ((-guard.tokens) / rate_f).min(5.0);
                    Duration::from_secs_f64(secs)
                } else {
                    Duration::ZERO
                }
            };

            if !wait_dur.is_zero() {
                tokio::time::sleep(wait_dur).await;
            }
        }
    }
}
