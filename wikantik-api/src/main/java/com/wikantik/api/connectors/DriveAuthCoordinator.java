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
package com.wikantik.api.connectors;

import java.util.Optional;

/** Drives the OAuth2 consent → refresh-token-store flow for a connector, keyed by connector id. */
public interface DriveAuthCoordinator {

    /** Outcome of {@link #completeAuthorization} — distinguishes the operator-actionable failure
     *  (credential store disabled: no master key → HTTP 503) from an upstream exchange failure
     *  (HTTP 502) and a bad connector id (HTTP 404). */
    enum AuthResult { SUCCESS, UNKNOWN_CONNECTOR, STORE_DISABLED, EXCHANGE_FAILED }

    /**
     * @param connectorId the connector to authorise
     * @param state       the anti-forgery value the consent screen sends back
     * @return the consent URL to send the operator to, or empty for an unknown connector id
     */
    Optional< String > authorizationUrl( String connectorId, String state );

    /**
     * Exchanges the authorisation code for a refresh token and stores it in the credential store.
     *
     * @param code the code the consent screen returned
     */
    AuthResult completeAuthorization( String connectorId, String code );
}
