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
 * Compact summary of a cluster.
 *
 * @param name         the cluster path
 * @param hubPage      the page declaring the cluster, or {@code null} when no hub does
 * @param articleCount members of the cluster and of its sub-clusters, each once, hub included
 * @param updatedAt    the latest {@code updated} among the members, or {@code null} when none has one
 */
public record ClusterSummary(
        String name,
        PageDescriptor hubPage,
        int articleCount,
        Instant updatedAt
) {}
