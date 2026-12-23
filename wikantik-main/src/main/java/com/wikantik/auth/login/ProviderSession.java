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
package com.wikantik.auth.login;

import java.time.Instant;

/**
 * A person's session at an OpenID Connect provider, as an ID token names it when they sign in and a logout token when
 * they sign out.
 *
 * @param issuer   the provider ({@code iss})
 * @param sid      the session, one per browser; null when the provider names none
 * @param subject  the person ({@code sub}); null only in a logout token that names just a session
 * @param issuedAt when the token was made, by the provider's clock; for a remember-me record, when that was made
 */
public record ProviderSession( String issuer, String sid, String subject, Instant issuedAt ) {
}
