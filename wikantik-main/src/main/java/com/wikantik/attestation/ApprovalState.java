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

import java.util.Locale;

/** The approval state of a page's current text (DPA-20). */
public enum ApprovalState {
    /** No approval, or every approval is withdrawn. */
    DRAFT,
    /** The newest approval's text is the current text. */
    APPROVED,
    /** The text differs from the newest approval's. */
    CHANGED_SINCE_APPROVAL,
    /** A person confirmed that the current text describes what was built. */
    BUILT,
    /** Such a confirmation exists, and the text has changed since. */
    CHANGED_SINCE_BUILT;

    /** The spelling the API uses. */
    public String wire() {
        return name().toLowerCase( Locale.ROOT );
    }
}
