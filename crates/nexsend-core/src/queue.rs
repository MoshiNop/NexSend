//! Transfer queue and multi-device fan-out scheduler.
//!
//! Manages queued transfers, enforces transport-aware concurrency limits so transfers
//! do not starve each other, and coordinates sending to multiple devices at once.

use crate::identity::DeviceId;
use crate::transfer::{TransferItemManifest, TransferStatus};
use crate::transport::TransportKind;
use serde::{Deserialize, Serialize};
use std::collections::VecDeque;

/// A scheduled transfer job in the queue.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct QueuedTransferJob {
    pub transfer_id: String,
    /// Optional fan-out batch ID when the user selects multiple target devices at once.
    pub fanout_batch_id: Option<String>,
    pub target_device_id: DeviceId,
    pub target_display_name: String,
    pub transport: TransportKind,
    pub items: Vec<TransferItemManifest>,
    pub total_bytes: u64,
    pub status: TransferStatus,
}

/// A queued file/folder delivery waiting for an offline paired (`Trusted` / `MyDevice`) peer to come online.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct PendingOfflineDelivery {
    pub queue_id: String,
    pub target_device_id: DeviceId,
    pub paths: Vec<String>,
    pub created_unix_ms: u64,
    /// How often the connection broke after the transfer had begun.
    #[serde(default)]
    pub interruptions: u32,
}

/// After this many the delivery stays failed, so that a device that always hangs up is not asked
/// for ever.
pub(crate) const MAX_OFFLINE_DELIVERY_INTERRUPTIONS: u32 = 5;

/// Scheduler controlling how many transfers run simultaneously across fast vs. slow transports.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TransferQueueScheduler {
    pub max_concurrent_fast_transports: usize,
    pub max_concurrent_bluetooth: usize,
    queue: VecDeque<QueuedTransferJob>,
    #[serde(default)]
    offline_deliveries: Vec<PendingOfflineDelivery>,
}

impl Default for TransferQueueScheduler {
    fn default() -> Self {
        Self {
            max_concurrent_fast_transports: 3,
            max_concurrent_bluetooth: 1,
            queue: VecDeque::new(),
            offline_deliveries: Vec::new(),
        }
    }
}

impl TransferQueueScheduler {
    pub fn new(max_concurrent_fast: usize, max_concurrent_ble: usize) -> Self {
        Self {
            max_concurrent_fast_transports: max_concurrent_fast.max(1),
            max_concurrent_bluetooth: max_concurrent_ble.max(1),
            queue: VecDeque::new(),
            offline_deliveries: Vec::new(),
        }
    }

    /// Enqueues a single transfer job or a multi-device fan-out batch, immediately promoting
    /// jobs to `InProgress` if concurrency slots are open.
    pub fn enqueue(&mut self, mut job: QueuedTransferJob) {
        job.status = TransferStatus::Queued;
        self.queue.push_back(job);
        self.promote_eligible_jobs();
    }

    /// Enqueues a multi-device fan-out batch (sending the same items to several devices at once).
    pub fn enqueue_multi_device_fanout(
        &mut self,
        fanout_batch_id: impl Into<String>,
        targets: Vec<(DeviceId, String, TransportKind)>,
        items: Vec<TransferItemManifest>,
    ) -> Vec<String> {
        let batch_id = fanout_batch_id.into();
        let total_bytes: u64 = items.iter().map(|i| i.size_bytes).sum();
        let mut created_ids = Vec::with_capacity(targets.len());

        for (idx, (device_id, display_name, transport)) in targets.into_iter().enumerate() {
            let tid = format!("{batch_id}-target-{}", idx + 1);
            created_ids.push(tid.clone());
            self.queue.push_back(QueuedTransferJob {
                transfer_id: tid,
                fanout_batch_id: Some(batch_id.clone()),
                target_device_id: device_id,
                target_display_name: display_name,
                transport,
                items: items.clone(),
                total_bytes,
                status: TransferStatus::Queued,
            });
        }

        self.promote_eligible_jobs();
        created_ids
    }

    /// Promotes `Queued` jobs to `InProgress` up to the per-transport concurrency limits.
    pub fn promote_eligible_jobs(&mut self) -> Vec<String> {
        let mut active_fast = self
            .queue
            .iter()
            .filter(|j| {
                j.status == TransferStatus::InProgress && j.transport != TransportKind::Bluetooth
            })
            .count();
        let mut active_ble = self
            .queue
            .iter()
            .filter(|j| {
                j.status == TransferStatus::InProgress && j.transport == TransportKind::Bluetooth
            })
            .count();

        let mut promoted = Vec::new();
        for job in &mut self.queue {
            if job.status != TransferStatus::Queued {
                continue;
            }
            if job.transport == TransportKind::Bluetooth {
                if active_ble < self.max_concurrent_bluetooth {
                    job.status = TransferStatus::InProgress;
                    active_ble += 1;
                    promoted.push(job.transfer_id.clone());
                }
            } else if active_fast < self.max_concurrent_fast_transports {
                job.status = TransferStatus::InProgress;
                active_fast += 1;
                promoted.push(job.transfer_id.clone());
            }
        }
        promoted
    }

    /// Removes a completed/cancelled/failed transfer job from the active queue so memory never leaks,
    /// and promotes the next eligible queued job.
    pub fn finish_job(&mut self, transfer_id: &str, _final_status: TransferStatus) -> Vec<String> {
        self.queue.retain(|j| j.transfer_id != transfer_id);
        self.promote_eligible_jobs()
    }

    /// Reorders a queued transfer job to the front (`move_to_front == true`) or back (`false`) of the queue,
    /// promoting eligible jobs immediately if a concurrency slot is open.
    pub fn reorder_job(&mut self, transfer_id: &str, move_to_front: bool) -> (bool, Vec<String>) {
        let Some(pos) = self.queue.iter().position(|j| j.transfer_id == transfer_id) else {
            return (false, Vec::new());
        };
        let Some(job) = self.queue.remove(pos) else {
            return (false, Vec::new());
        };
        if move_to_front {
            let first_waiting = self
                .queue
                .iter()
                .position(|j| j.status != TransferStatus::InProgress)
                .unwrap_or(self.queue.len());
            self.queue.insert(first_waiting, job);
        } else {
            self.queue.push_back(job);
        }
        let promoted = self.promote_eligible_jobs();
        (true, promoted)
    }

    /// Pauses an active job and frees its concurrency slot for the next queued transfer.
    pub fn pause_job(&mut self, transfer_id: &str) -> Vec<String> {
        if let Some(job) = self.queue.iter_mut().find(|j| j.transfer_id == transfer_id) {
            job.status = TransferStatus::Paused;
        }
        self.promote_eligible_jobs()
    }

    /// Resumes a paused job (re-entering the queue or starting immediately if a slot is free).
    pub fn resume_job(&mut self, transfer_id: &str) -> Vec<String> {
        if let Some(job) = self.queue.iter_mut().find(|j| j.transfer_id == transfer_id) {
            if job.status == TransferStatus::Paused {
                job.status = TransferStatus::Queued;
            }
        }
        self.promote_eligible_jobs()
    }

    pub fn jobs(&self) -> Vec<QueuedTransferJob> {
        self.queue.iter().cloned().collect()
    }

    /// Stores an offline delivery to be automatically drained when `target_device_id` is discovered.
    pub fn enqueue_offline_delivery(&mut self, delivery: PendingOfflineDelivery) {
        if self.offline_deliveries.len() >= 512 {
            self.offline_deliveries.remove(0);
        }
        self.offline_deliveries.push(delivery);
    }

    /// Drains and returns all pending offline deliveries targeting `device_id`.
    pub fn drain_offline_deliveries_for(&mut self, device_id: &str) -> Vec<PendingOfflineDelivery> {
        let mut matched = Vec::new();
        let mut remaining = Vec::with_capacity(self.offline_deliveries.len());
        for item in self.offline_deliveries.drain(..) {
            if item.target_device_id == device_id {
                matched.push(item);
            } else {
                remaining.push(item);
            }
        }
        self.offline_deliveries = remaining;
        matched
    }

    /// Returns a snapshot of all pending offline deliveries.
    pub fn pending_offline_deliveries(&self) -> Vec<PendingOfflineDelivery> {
        self.offline_deliveries.clone()
    }
}
