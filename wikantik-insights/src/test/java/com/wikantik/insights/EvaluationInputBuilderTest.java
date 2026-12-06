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
package com.wikantik.insights;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pins the builder defaults (the always-open contract of {@code evaluate}) and its required fields. */
class EvaluationInputBuilderTest {

    private static final LocalDate TODAY = LocalDate.of( 2026, 1, 1 );

    @Test
    void defaultsReproduceTheAlwaysOpenContract() {
        final EvaluationInput in = EvaluationInput.builder()
                .pageFacts( new MapPageFacts( Map.of() ) ).today( TODAY )
                .config( OpportunityEngineConfig.defaults() ).build();
        assertEquals( Integer.MAX_VALUE, in.siteImpressions28d() );
        assertTrue( in.demandRows().isEmpty() && in.visibilityRows().isEmpty() && in.imported().isEmpty()
                && in.snoozes().isEmpty() && in.lastChangeByTarget().isEmpty() && in.calibratedTypes().isEmpty() );
        assertTrue( in.curve() != null );
    }

    @Test
    void missingRequiredFieldsAreNamed() {
        final EvaluationInput.Builder b = EvaluationInput.builder();
        assertTrue( assertThrows( NullPointerException.class, b::build ).getMessage().contains( "pageFacts" ) );
        b.pageFacts( new MapPageFacts( Map.of() ) );
        assertTrue( assertThrows( NullPointerException.class, b::build ).getMessage().contains( "today" ) );
        b.today( TODAY );
        assertTrue( assertThrows( NullPointerException.class, b::build ).getMessage().contains( "config" ) );
    }
}
