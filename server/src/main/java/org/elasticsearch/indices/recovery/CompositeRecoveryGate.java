/*
 * Copyright Elasticsearch B.V. and/or licensed to Elasticsearch B.V. under one
 * or more contributor license agreements. Licensed under the "Elastic License
 * 2.0", the "GNU Affero General Public License v3.0 only", and the "Server Side
 * Public License v 1"; you may not use this file except in compliance with, at
 * your election, the "Elastic License 2.0", the "GNU Affero General Public
 * License v3.0 only", or the "Server Side Public License, v 1".
 */

package org.elasticsearch.indices.recovery;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/// A [RecoveryGate] that combines the data node's registered gates into a single node-wide decision, so the recovery scheduler always
/// consults just one gate.
///
/// It is a *pure aggregator*: [#evaluate] re-reads the child gates live (most-restrictive-wins) and returns the aggregate decision with
/// no side effects — it never notifies, mutates, or blocks — so the scheduler can call it (even under its own lock) with no risk of
/// re-entrancy, and it never goes stale. All the stateful concerns — detecting when the aggregate transitions, timing how long the node
/// is held back, and emitting metrics — live in the scheduler ([ThrottlingRecoveryService]), which reads [#evaluate] on every dispatch
/// attempt and compares it to the state it last saw.
///
/// A child gate reports a possible change by invoking the handler set via [RecoveryGate#setGateChangeHandler]; the composite forwards
/// the scheduler's re-check handler (set on it via the same method) to each child, so a child change simply re-runs the scheduler's
/// dispatch/re-check — where the transition is then detected and published. Because the scheduler re-reads [#evaluate] live, a change a
/// child fails to announce is still picked up on the next dispatch attempt.
public class CompositeRecoveryGate implements RecoveryGate {

    private final List<RecoveryGate> gates = new CopyOnWriteArrayList<>();

    /// Invoked by a child gate when its decision may have changed. The recovery scheduler sets this (via [#setGateChangeHandler]) to
    /// its re-check so it re-reads the gates and updates dispatch and metrics; the composite forwards it to each child as their change
    /// handler. Set once, before gates are added.
    private volatile Runnable gateChangeHandler = () -> {};

    @Override
    public void setGateChangeHandler(Runnable gateChangeHandler) {
        this.gateChangeHandler = gateChangeHandler;
    }

    public void addGate(RecoveryGate gate) {
        gates.add(gate);
        // Forward the scheduler's re-check: a child change re-runs dispatch, which re-reads evaluate() and detects/publishes any
        // transition. Gates are registered at startup before any recovery is queued, so the gate is first consulted on the first
        // dispatch attempt; no explicit re-check is needed on add.
        gate.setGateChangeHandler(gateChangeHandler);
    }

    // visible for testing
    boolean isEmpty() {
        return gates.isEmpty();
    }

    /// Returns the node's current aggregate decision: a live, side-effect-free aggregation of the child gates. Most-restrictive-wins —
    /// the first child whose decision is not "may run" short-circuits and its own decision is returned (identifying the blocking gate
    /// and its reason); if none blocks, [RecoveryGate.Decision#RUN]. When empty (the default) nothing blocks.
    ///
    /// Pure: it never notifies or mutates, so the scheduler may call it under its own lock without re-entrancy. It re-reads the gates
    /// every call (each child's [RecoveryGate#evaluate] being O(1)), so it never goes stale. Lock-free.
    @Override
    public RecoveryGate.Decision evaluate() {
        for (RecoveryGate gate : gates) {
            final RecoveryGate.Decision decision = gate.evaluate();
            if (decision.mayRun() == false) {
                // Node-wide block: no point consulting further gates (most-restrictive-wins).
                return decision;
            }
        }
        return RecoveryGate.Decision.RUN;
    }
}
