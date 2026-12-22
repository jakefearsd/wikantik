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
import java.util.List;
import java.util.Map;

/**
 * Full details of a cluster: hub page, member pages, per-tag counts, freshness.
 *
 * @param name            the cluster path
 * @param hubPage         the page declaring the cluster, or {@code null} when no hub does
 * @param articles        every page that is a member of the cluster or of one of its sub-clusters, each once, hub included;
 *                        no ordering is promised
 * @param tagDistribution displayed tag to number of member pages carrying it
 * @param updatedAt       the latest {@code updated} among the members, or {@code null} when none has one
 */
public record ClusterDetails(
        String name,
        PageDescriptor hubPage,
        List< PageDescriptor > articles,
        Map< String, Integer > tagDistribution,
        Instant updatedAt
) {
    public ClusterDetails {
        articles        = articles        == null ? List.of() : List.copyOf( articles );
        tagDistribution = tagDistribution == null ? Map.of()  : Map.copyOf( tagDistribution );
    }
}
