/*
    Licensed to the Apache Software Foundation (ASF) under one
    or more contributor license agreements.  See the NOTICE file
    distributed with this work for additional information
    regarding copyright ownership.  The ASF licenses this file
    to you under the Apache License, Version 2.0 (the
    "License"); you may not use this file except in compliance
    with the License.  You may obtain a copy of the License at

       http://www.apache.org/licenses/LICENSE-2.0

    Unless required by applicable law or agreed to in writing,
    software distributed under the License is distributed on an
    "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
    KIND, either express or implied.  See the License for the
    specific language governing permissions and limitations
    under the License.
 */
package com.wikantik.insights.runtime;

import com.wikantik.insights.EffectEvaluator;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** Audit row S4. */
class EffectEvaluationSchedulerActiveOnlyTest {

    @Test
    void doesNothingWhileNotActive() {
        final EffectEvaluator evaluator = mock( EffectEvaluator.class );
        final EffectEvaluationScheduler s = new EffectEvaluationScheduler( evaluator, 24 );
        s.setMayRun( () -> false );
        s.runOnce();
        verify( evaluator, never() ).evaluatePending( any( LocalDate.class ) );
    }

    @Test
    void runsWhenActive() {
        final EffectEvaluator evaluator = mock( EffectEvaluator.class );
        final AtomicBoolean active = new AtomicBoolean( false );
        final EffectEvaluationScheduler s = new EffectEvaluationScheduler( evaluator, 24 );
        s.setMayRun( active::get );
        s.runOnce();
        active.set( true );
        s.runOnce();
        verify( evaluator, times( 1 ) ).evaluatePending( any( LocalDate.class ) );
    }
}
