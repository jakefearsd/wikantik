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
package com.wikantik.collab.model;

import java.util.Map;
import java.util.Objects;

/**
 * Result of a publish: the version now latest and the body/meta as actually saved (filters may alter them).
 * {@code savedBody} is the stored text (CRLF line endings, trailing CRLF); callers apply {@code CollabText.toLf}.
 * {@code unchanged} is true when the save stored no new version (normalising or a save filter made the text the latest version's); {@code version} is then that latest.
 */
public record PublishOutcome( int version, String savedBody, Map< String, Object > savedMeta, boolean unchanged ) {
    public PublishOutcome {
        ModelChecks.nonNegative( version, "version" );
        Objects.requireNonNull( savedBody, "savedBody" );
        savedMeta = ModelChecks.copyMeta( savedMeta, "savedMeta" );
    }
}
