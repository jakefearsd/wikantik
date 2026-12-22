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
package com.wikantik.api.pagegraph;

import java.time.Instant;

/**
 * Snapshot of the structural index's liveness, lag, and last-rebuild metrics.
 *
 * @param status                    whether the index is serving
 * @param pages                     pages in the projection
 * @param unclaimedCanonicalIds     pages indexed under a synthesised canonical_id because their frontmatter has none
 * @param lastRebuildStartedAt      when the latest full rebuild began, or {@code null} if none has run
 * @param lastRebuildFinishedAt     when it ended, or {@code null} while it runs or if it failed to enumerate the pages
 * @param lastRebuildDurationMillis how long it took, in milliseconds
 * @param lagSeconds                how far, in seconds, the index is behind the page store
 */
public record IndexHealth(
        Status status,
        int pages,
        int unclaimedCanonicalIds,
        Instant lastRebuildStartedAt,
        Instant lastRebuildFinishedAt,
        long lastRebuildDurationMillis,
        long lagSeconds
) {
    /** {@code DOWN} until the first rebuild starts; {@code DEGRADED} when a rebuild could not list the pages. */
    public enum Status { UP, REBUILDING, DEGRADED, DOWN }
}
