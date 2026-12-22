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
package com.wikantik.auth.sso;

/**
 * What Wikantik reads from an identity provider's assertion to find the account. Only the issuer and the subject are an
 * identity; the login name is used, never trusted as one.
 *
 * @param issuer      the ID token's issuer; null when there is none (SAML) or the assertion has no subject of its own
 * @param subject     the provider's stable id for the person; the login name when the assertion has none
 * @param linkSubject the value the person's existing account is linked by ({@code sso.subject}): the subject itself, or
 *                    the configured link claim's value; null when that claim is configured but missing
 * @param brokered    true when a link claim is configured: only then does {@code linkSubject} name an account whose
 *                    login name differs, since without it a subject could be another provider's id
 * @param loginName   the login name the assertion maps to, possibly null
 */
record SsoClaims( String issuer, String subject, String linkSubject, boolean brokered, String loginName ) {

    /** True when the assertion names a person by issuer and subject, so the account can be remembered by them. */
    boolean hasIdentity() {
        return issuer != null && subject != null;
    }

    /** The {@code sso.subject} a new account gets: the link value, so it is found with or without the broker. */
    String subjectForNewAccount() {
        return linkSubject != null ? linkSubject : subject;
    }
}
