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
package com.wikantik.connectors.gdrive;

import java.io.IOException;

/** Thin wrapper over the Google OAuth2 endpoints used by the Drive connector consent flow. */
public interface DriveOAuthService {
    /** The Google consent URL to send the admin to; {@code state} is echoed back on the redirect. */
    String authorizationUrl( String clientId, String redirectUri, String state );
    /** Exchanges the one-time authorization {@code code} for a refresh token. A failure must not carry
     *  the code or any token in its message or cause. */
    String exchangeCodeForRefreshToken( String clientId, String clientSecret, String redirectUri, String code ) throws IOException;
}
