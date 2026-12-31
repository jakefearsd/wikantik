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

import java.time.Instant;

/**
 * One page's row in {@code page_body_state}.
 *
 * @param canonicalId the page
 * @param seq         position in the change list: a new value on every change of body, deletion or approval
 * @param slug        the page's current name
 * @param version     the current version, or null
 * @param bodyHash    hash of the current body, or null
 * @param changedAt   when {@code seq} was last taken
 * @param deleted     whether the page is gone
 */
public record PageBodyState( String canonicalId, long seq, String slug, Integer version, String bodyHash,
                             Instant changedAt, boolean deleted ) {
}
