/*
 * Copyright Elasticsearch B.V. and/or licensed to Elasticsearch B.V. under one
 * or more contributor license agreements. Licensed under the "Elastic License
 * 2.0", the "GNU Affero General Public License v3.0 only", and the "Server Side
 * Public License v 1"; you may not use this file except in compliance with, at
 * your election, the "Elastic License 2.0", the "GNU Affero General Public
 * License v3.0 only", or the "Server Side Public License, v 1".
 */

package org.elasticsearch.indices.recovery;

import java.util.function.LongSupplier;

/// Reads the node-wide recovery gate and detects when its decision transitions (blocked ↔ may-run), reporting each transition to the
/// [RecoverySchedulingListener] for metrics and timing how long the node stayed blocked. It remembers the decision observed at the last
/// transition — its [RecoveryGate.Decision#mayRun] is the current state and, while blocking, its [RecoveryGate.Decision#gateName] is
/// the responsible gate — together with when that transition happened, so a later decision with a different `mayRun()` is a transition
/// whose blocked duration is measurable.
///
/// Used by [ThrottlingRecoveryService] on every dispatch attempt. Thread-safe and self-contained: [#check] evaluates the gate and
/// records the transition atomically under its own lock (so concurrent callers observe transitions in one consistent order), then emits
/// the metric off that lock and returns the current decision for the caller to gate dispatch. It is therefore safe to call without
/// holding the scheduler's monitor.
final class RecoveryGateMonitor {

    private final RecoveryGate recoveryGate;
    private final RecoverySchedulingListener schedulingListener;
    private final LongSupplier relativeTimeInMillisSupplier;

    /// The decision observed at the last transition (initially may-run). Its `mayRun()` is the current state; while blocking, its
    /// `gateName()` names the responsible gate. Guarded by `this`.
    private RecoveryGate.Decision lastTransitionDecision = RecoveryGate.Decision.RUN;

    /// Monotonic time (millis) of the last transition, used to measure how long the node stayed in that state. Guarded by `this`.
    private long lastTransitionMillis;

    RecoveryGateMonitor(
        RecoveryGate recoveryGate,
        RecoverySchedulingListener schedulingListener,
        LongSupplier relativeTimeInMillisSupplier
    ) {
        this.recoveryGate = recoveryGate;
        this.schedulingListener = schedulingListener;
        this.relativeTimeInMillisSupplier = relativeTimeInMillisSupplier;
        this.lastTransitionMillis = relativeTimeInMillisSupplier.getAsLong();
    }

    /// Evaluates the gate, reports the transition it caused (if any) to the scheduling listener, and returns the current decision for
    /// the caller to gate dispatch. The evaluate-and-record step is atomic (so transitions are observed in one consistent order); the
    /// metric is emitted afterwards, off the lock.
    RecoveryGate.Decision check() {
        final RecoveryGate.Decision current;
        final RecoveryGate.Decision previous;
        final long blockedTimeMillis;
        synchronized (this) {
            current = recoveryGate.evaluate();
            if (current.mayRun() == lastTransitionDecision.mayRun()) {
                return current; // no transition
            }
            previous = lastTransitionDecision;
            final long now = relativeTimeInMillisSupplier.getAsLong();
            blockedTimeMillis = now - lastTransitionMillis;
            lastTransitionDecision = current;
            lastTransitionMillis = now;
        }
        // mayRun() true means we just unblocked (previous was the blocking gate); false means we just started blocking.
        if (current.mayRun()) {
            schedulingListener.onRecoveriesUnblocked(previous.gateName(), blockedTimeMillis);
        } else {
            schedulingListener.onRecoveriesBlocked(current.gateName());
        }
        return current;
    }
}
