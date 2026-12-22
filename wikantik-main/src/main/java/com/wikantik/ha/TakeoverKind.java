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
package com.wikantik.ha;

import java.util.Locale;

/** How the lease changed hands; the column value is {@link #column()}. */
public enum TakeoverKind {
    PLANNED, UNPLANNED;

    /** The lowercase value stored in the lease row. */
    public String column() {
        return name().toLowerCase( Locale.ROOT );
    }

    /** The kind stored as {@code value}, or null when the column is null; unknown text throws {@link IllegalArgumentException}. */
    public static TakeoverKind fromColumn( final String value ) {
        return value == null ? null : valueOf( value.toUpperCase( Locale.ROOT ) );
    }
}
