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
package com.wikantik.featured;

import java.util.List;

/** A ranked list of canonical ids from one curation strategy. */
public interface CurationSource {

    /** The strategy name; one of {@link CurationConfig#SOURCES}, as stored in {@link CurationConfig#source()}. */
    String name();

    /**
     * Canonical ids, best first, at most {@code limit} long (empty when {@code limit}
     * is zero or less). Ids may repeat and are not yet checked for existence or eligibility; {@link FeaturedSelection} does that.
     */
    List< String > rank( CurationConfig config, int limit );
}
