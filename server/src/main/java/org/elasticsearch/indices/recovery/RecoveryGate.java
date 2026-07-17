/*
 * Copyright Elasticsearch B.V. and/or licensed to Elasticsearch B.V. under one
 * or more contributor license agreements. Licensed under the "Elastic License
 * 2.0", the "GNU Affero General Public License v3.0 only", and the "Server Side
 * Public License v 1"; you may not use this file except in compliance with, at
 * your election, the "Elastic License 2.0", the "GNU Affero General Public
 * License v3.0 only", or the "Server Side Public License, v 1".
 */

package org.elasticsearch.indices.recovery;

import java.util.Objects;

/// Decides whether this data node may start new recoveries right now, in addition to the simple concurrency bound
/// enforced by [ThrottlingRecoveryService].
///
/// The decision is node-wide: a gate either allows all new recoveries to start or blocks all of them (see [Decision]).
/// Gates are consulted when a recovery slot is available, allowing additional data-node-local criteria (such as heap or
/// other resource pressure) to hold recoveries back until conditions improve, rather than relying solely on the master.
///
/// Multiple gates are combined by [CompositeRecoveryGate], which is itself a `RecoveryGate` (most-restrictive-wins), so the recovery
/// scheduler always consults a single gate.
///
/// Implementations must be fast and non-blocking: [#evaluate] is called while holding the scheduler lock and sometimes on
/// the cluster applier thread. They must not throw, must not block, and must not call back into recovery scheduling from
/// within [#evaluate].
public interface RecoveryGate {

    /// Evaluates whether new recoveries may start now on this node. See [Decision].
    Decision evaluate();

    /// Sets a handler the gate must invoke whenever its [#evaluate] decision may have changed — both when it starts blocking and when
    /// it stops. Invoking it asks the recovery scheduler to re-check the gate so it can hold recoveries back or wake them promptly,
    /// rather than waiting for the next enqueue or slot release.
    ///
    /// A gate whose decision depends on a signal external to the scheduler MUST arrange to invoke the handler when that signal
    /// changes — from a settings watcher, its own periodic poll of a live value, etc. Gates that never block can leave this as the
    /// default no-op. The handler is safe to invoke from any thread and must not be invoked from within [#evaluate].
    default void setGateChangeHandler(Runnable gateChangeHandler) {}

    /// The outcome of evaluating a [RecoveryGate].
    ///
    /// `mayRun` is the node-wide decision: `true` means new recoveries may start now, `false` means the node should hold back every
    /// queued recovery (e.g. because it is under resource pressure) until conditions improve. It is a boolean for now; if more
    /// decision kinds are ever needed it can be widened to an enum.
    ///
    /// `gateName` identifies the gate that made this decision — the name of the blocking gate for a block decision, empty for a
    /// may-run decision (no gate is holding recoveries). It is low cardinality and therefore safe to use as a metric attribute
    /// (unlike `reason`).
    ///
    /// `reason` is a human-readable explanation intended for logging only; it must NOT be used as a metric attribute since it
    /// may be high cardinality. Empty for a may-run decision.
    record Decision(boolean mayRun, String gateName, String reason) {

        /// Shared instance for the common "may start now" decision (no gate is responsible, so `gateName`/`reason` are empty).
        public static final Decision RUN = new Decision(true, "", "");

        public Decision {
            Objects.requireNonNull(gateName, "gateName");
            Objects.requireNonNull(reason, "reason");
        }

        /// Creates a node-wide block decision (`mayRun == false`) by the named gate, with a human-readable reason (for logging only).
        public static Decision block(String gateName, String reason) {
            return new Decision(false, gateName, reason);
        }
    }
}
