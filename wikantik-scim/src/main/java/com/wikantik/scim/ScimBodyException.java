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
package com.wikantik.scim;

import java.util.function.Supplier;

/**
 * A request body whose JSON is valid but whose values have the wrong shape for the SCIM schema (an
 * {@code emails} entry that is a string, a {@code name} that is a number, ...). The resource answers it
 * with a SCIM 400 ({@code invalidSyntax}, RFC 7644 section 3.12) instead of letting Gson's
 * {@code IllegalStateException} reach the container as an HTML 500.
 */
final class ScimBodyException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    ScimBodyException( final String message, final Throwable cause ) {
        super( message, cause );
    }

    /** Runs a pure read of the parsed JSON, turning Gson's wrong-shape failures into a {@link ScimBodyException}. */
    static < T > T guard( final Supplier< T > read ) {
        try {
            return read.get();
        } catch ( final IllegalStateException | UnsupportedOperationException | ClassCastException | NumberFormatException e ) {
            throw new ScimBodyException( "Request body does not match the SCIM schema: " + e.getMessage(), e );
        }
    }

    /** {@link #guard(Supplier)} for a read that returns nothing. */
    static void guard( final Runnable read ) {
        guard( () -> {
            read.run();
            return null;
        } );
    }
}
