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

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Validates {@code DATE} and {@code DATETIME} frontmatter fields. Advisory only (a malformed value is a
 * WARNING, never blocking). Split out of {@link SchemaDrivenFrontmatterValidator}.
 */
final class DateFieldValidator {
    private static final Logger LOG = LogManager.getLogger( SchemaDrivenFrontmatterValidator.class );

    private DateFieldValidator() {
    }

    /**
     * @param allowInstant {@code true} for {@code DATETIME} fields, which also accept an ISO instant or offset
     *                     date-time; {@code false} accepts only a plain ISO date
     */
    static void validate( final FieldSpec spec, final Object raw,
                               final List< FieldViolation > out, final boolean allowInstant ) {
        if ( raw == null ) {
            return;
        }
        // SnakeYAML parses YAML date/timestamp scalars (e.g. `date: 2026-03-20`) into a
        // java.util.Date, not a String. Such a value is already a valid temporal — accept it
        // (its toString() is "Fri Mar 20 ..." which would otherwise fail ISO parsing below).
        if ( raw instanceof java.util.Date || raw instanceof java.util.Calendar ) {
            return;
        }
        final String val = raw.toString().trim();
        if ( val.isEmpty() || parsesAsTemporal( val, allowInstant ) ) {
            return;
        }
        // Advisory, not blocking: the corpus has non-ISO dates (localized strings, "YYYY-MM-DD"
        // placeholders); blocking would break editing those pages. Warn rather than 422.
        out.add( FieldViolation.of( spec.key(), Severity.WARNING, spec.key() + ".date.malformed",
                "'" + spec.key() + "' is not a valid "
                        + ( allowInstant ? "ISO-8601 timestamp" : "ISO date (YYYY-MM-DD)" )
                        + ": \"" + val + "\"." ) );
    }

    private static boolean parsesAsTemporal( final String val, final boolean allowInstant ) {
        try {
            LocalDate.parse( val );
            return true;
        } catch ( final DateTimeParseException notADate ) {
            LOG.debug( "'{}' is not a plain ISO date: {}", val, notADate.getMessage() );
            // not a plain date; try richer forms below when allowed
        }
        if ( allowInstant ) {
            try {
                Instant.parse( val );
                return true;
            } catch ( final DateTimeParseException notAnInstant ) {
                LOG.debug( "'{}' is not an ISO instant: {}", val, notAnInstant.getMessage() );
                // try offset-date-time below
            }
            try {
                OffsetDateTime.parse( val );
                return true;
            } catch ( final DateTimeParseException notAnOffsetDateTime ) {
                LOG.debug( "'{}' is not an ISO offset date-time: {}", val, notAnOffsetDateTime.getMessage() );
                // falls through to false
            }
        }
        return false;
    }
}
