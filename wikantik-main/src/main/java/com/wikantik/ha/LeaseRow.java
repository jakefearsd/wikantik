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

import java.time.Instant;

/**
 * One read of the {@code ha_lease} row; {@code expired} is decided by the database's {@code now()}, and {@code now} is
 * that {@code now()} (null when unknown). A release sets {@code expires = now()}, so on a released row {@code expires}
 * is the release instant; {@code holder_version} survives a release. {@code stackRestarted}: the row was last renewed
 * before this Postgres started ({@code renewed < pg_postmaster_start_time()}), which on a single host means the whole
 * stack restarted since the holder last renewed (rule D3.2).
 */
public record LeaseRow( String holder, long epoch, Instant expires, Instant renewed, boolean released,
                        String holderVersion, Instant lastTakeover, TakeoverKind takeoverKind, boolean hold,
                        boolean expired, Instant now, boolean stackRestarted ) {
}
