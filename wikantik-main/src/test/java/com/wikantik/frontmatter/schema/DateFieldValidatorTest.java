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
package com.wikantik.frontmatter.schema;

import com.wikantik.api.frontmatter.schema.FieldSpec;
import com.wikantik.api.frontmatter.schema.FieldViolation;
import com.wikantik.api.frontmatter.schema.Severity;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DateFieldValidatorTest {

    private static final FieldSpec SPEC = FieldSpec.text( "stamp", "Stamp" );

    private static List< FieldViolation > run( final Object raw, final boolean allowInstant ) {
        final List< FieldViolation > out = new ArrayList<>();
        DateFieldValidator.validate( SPEC, raw, out, allowInstant );
        return out;
    }

    @Test
    void instantAcceptedWhenAllowed() {
        assertTrue( run( "2026-03-20T10:15:30Z", true ).isEmpty() );
    }

    @Test
    void offsetDateTimeAcceptedWhenAllowed() {
        assertTrue( run( "2026-03-20T10:15:30+02:00", true ).isEmpty() );
    }

    @Test
    void plainDateStillAcceptedWhenInstantAllowed() {
        assertTrue( run( "2026-03-20", true ).isEmpty() );
    }

    @Test
    void malformedInstantWarnsWithTimestampMessage() {
        final List< FieldViolation > v = run( "2026-03-20T25:99:00Z", true );
        assertEquals( 1, v.size() );
        assertEquals( Severity.WARNING, v.get( 0 ).severity() );
        assertEquals( "stamp.date.malformed", v.get( 0 ).code() );
        assertTrue( v.get( 0 ).message().contains( "ISO-8601 timestamp" ), v.get( 0 ).message() );
        assertTrue( v.get( 0 ).message().contains( "2026-03-20T25:99:00Z" ) );
    }

    @Test
    void instantRejectedWhenNotAllowed() {
        final List< FieldViolation > v = run( "2026-03-20T10:15:30Z", false );
        assertEquals( 1, v.size() );
        assertEquals( Severity.WARNING, v.get( 0 ).severity() );
        assertTrue( v.get( 0 ).message().contains( "ISO date (YYYY-MM-DD)" ), v.get( 0 ).message() );
    }

    @Test
    void nullBlankAndDateObjectsProduceNoViolation() {
        assertTrue( run( null, true ).isEmpty() );
        assertTrue( run( "   ", true ).isEmpty() );
        assertTrue( run( new java.util.Date(), false ).isEmpty() );
    }
}
