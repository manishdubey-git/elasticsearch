/*
 * Copyright Elasticsearch B.V. and/or licensed to Elasticsearch B.V. under one
 * or more contributor license agreements. Licensed under the "Elastic License
 * 2.0", the "GNU Affero General Public License v3.0 only", and the "Server Side
 * Public License v 1"; you may not use this file except in compliance with, at
 * your election, the "Elastic License 2.0", the "GNU Affero General Public
 * License v3.0 only", or the "Server Side Public License, v 1".
 */

package org.elasticsearch.indices.recovery;

import org.elasticsearch.indices.recovery.RecoveryGate.Decision;
import org.elasticsearch.test.ESTestCase;

import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.equalTo;

public class CompositeRecoveryGateTests extends ESTestCase {

    public void testEmptyMayRun() {
        final var composite = new CompositeRecoveryGate();
        assertTrue(composite.isEmpty());
        assertTrue(composite.evaluate().mayRun());
    }

    public void testAllRunMayRun() {
        final var composite = new CompositeRecoveryGate();
        composite.addGate(new TestGate(Decision.RUN));
        composite.addGate(new TestGate(Decision.RUN));
        assertTrue(composite.evaluate().mayRun());
    }

    public void testAnyBlockReturnsBlockingGateDecision() {
        final var composite = new CompositeRecoveryGate();
        composite.addGate(new TestGate(Decision.RUN));
        composite.addGate(new TestGate(Decision.block("b", "busy")));
        composite.addGate(new TestGate(Decision.RUN));

        final Decision decision = composite.evaluate();
        // The blocking gate's own decision is returned (most-restrictive-wins), identifying the gate and its reason.
        assertFalse(decision.mayRun());
        assertThat(decision.gateName(), equalTo("b"));
        assertThat(decision.reason(), equalTo("busy"));
    }

    public void testShortCircuitsOnFirstBlock() {
        final var composite = new CompositeRecoveryGate();
        composite.addGate(new TestGate(Decision.block("first", "first")));
        // A gate after a node-wide block must not be evaluated.
        composite.addGate(new RecoveryGate() {
            @Override
            public Decision evaluate() {
                throw new AssertionError("gates after a node-wide block must not be evaluated");
            }
        });
        assertFalse(composite.evaluate().mayRun());
    }

    public void testChildGateChangeRunsGateChangeHandler() {
        // The composite forwards its change handler to each child, so a child reporting a change re-checks (adding a gate does not).
        final var composite = new CompositeRecoveryGate();
        final AtomicInteger reChecks = new AtomicInteger();
        composite.setGateChangeHandler(reChecks::incrementAndGet);

        final var gate = new TestGate(Decision.RUN);
        composite.addGate(gate);
        assertThat(reChecks.get(), equalTo(0));
        gate.fireGateChange(); // +1
        gate.fireGateChange(); // +1
        assertThat(reChecks.get(), equalTo(2));
    }

    private static class TestGate implements RecoveryGate {
        private volatile Decision decision;
        private volatile Runnable gateChangeHandler = () -> {};

        TestGate(Decision decision) {
            this.decision = decision;
        }

        @Override
        public Decision evaluate() {
            return decision;
        }

        @Override
        public void setGateChangeHandler(Runnable gateChangeHandler) {
            this.gateChangeHandler = gateChangeHandler;
        }

        void fireGateChange() {
            gateChangeHandler.run();
        }
    }
}
