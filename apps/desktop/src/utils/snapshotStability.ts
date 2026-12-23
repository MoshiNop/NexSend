import { useRef } from "react";
import type { CoreStateSnapshot } from "../bridge";

/**
 * True when `next` differs from `prev` only in the byte counters of running
 * transfers: every other field is the same object, and the list of active
 * transfers holds the same transfers in the same states.
 *
 * A running transfer reports progress many times a second, and each report
 * replaces `active_transfers` while leaving the rest of the snapshot untouched.
 */
export function differsOnlyInTransferProgress(
  prev: CoreStateSnapshot,
  next: CoreStateSnapshot,
): boolean {
  if (prev === next) return true;
  const prevRecord = prev as unknown as Record<string, unknown>;
  const nextRecord = next as unknown as Record<string, unknown>;
  const keys = new Set([...Object.keys(prevRecord), ...Object.keys(nextRecord)]);
  for (const key of keys) {
    if (key === "active_transfers") continue;
    if (!Object.is(prevRecord[key], nextRecord[key])) return false;
  }
  const a = prev.active_transfers;
  const b = next.active_transfers;
  if (a === b) return true;
  if (a.length !== b.length) return false;
  for (let i = 0; i < a.length; i++) {
    if (a[i].transfer_id !== b[i].transfer_id || a[i].status !== b[i].status) return false;
  }
  return true;
}

/**
 * The snapshot for screens that do not draw transfer progress. It keeps its
 * identity while only byte counters move, so those screens (wrapped in
 * `React.memo`) are not rendered again on every progress report.
 *
 * The byte counters inside `active_transfers` of the returned snapshot can lag
 * behind; which transfers exist and their states never do. A screen that draws
 * progress must take the live snapshot instead.
 */
export function useProgressQuietSnapshot(
  snapshot: CoreStateSnapshot | null,
): CoreStateSnapshot | null {
  const held = useRef(snapshot);
  const previous = held.current;
  if (previous !== snapshot) {
    const keep = previous !== null && snapshot !== null && differsOnlyInTransferProgress(previous, snapshot);
    if (!keep) held.current = snapshot;
  }
  return held.current;
}
