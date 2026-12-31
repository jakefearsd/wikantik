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
package com.wikantik.attestation;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The requirement sections of one page, in page order. Every heading is listed, so an identifier that names two headings
 * appears twice and is reported as ambiguous.
 */
public record RequirementSections( List< RequirementSection > sections ) {

    /** What looking one identifier up gives. */
    public sealed interface Lookup permits Found, Missing, Ambiguous {
    }

    /** Exactly one heading carries the identifier. */
    public record Found( RequirementSection section ) implements Lookup {
    }

    /** No heading carries the identifier. */
    public record Missing() implements Lookup {
    }

    /** More than one heading carries the identifier. */
    public record Ambiguous() implements Lookup {
    }

    public RequirementSections {
        sections = List.copyOf( sections );
    }

    /** The identifiers that appear on more than one requirement heading. */
    public Set< String > ambiguousIds() {
        final Set< String > seen = new HashSet<>();
        return sections.stream().map( RequirementSection::id ).filter( id -> !seen.add( id ) )
                .collect( Collectors.toUnmodifiableSet() );
    }

    /** Looks one identifier up. The match is exact and case-sensitive. */
    public Lookup lookup( final String id ) {
        final List< RequirementSection > matches = sections.stream().filter( s -> s.id().equals( id ) ).toList();
        if ( matches.isEmpty() ) {
            return new Missing();
        }
        return matches.size() == 1 ? new Found( matches.get( 0 ) ) : new Ambiguous();
    }
}
