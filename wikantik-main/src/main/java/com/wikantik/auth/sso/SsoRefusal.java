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
 * Why Wikantik declined a sign-in the identity provider had accepted. {@link SSOLoginModule} leaves the reason on the
 * request ({@link #REQUEST_ATTRIBUTE}), because the JAAS layer reports only "no principals", and
 * {@link SSOCallbackServlet} sends the browser to {@code /login?error=<code>}. Codes are fixed words: never a claim.
 */
public enum SsoRefusal {
    /** The login name belongs to an account that is not linked to this person. */
    ACCOUNT_EXISTS( "sso_account_exists" ),
    /** The person's account is locked or deactivated. */
    LOCKED( "sso_account_locked" ),
    /** Several accounts carry the person's link value and the login name does not say which one is meant. */
    AMBIGUOUS( "sso_refused" ),
    /** The assertion carries no usable login name. */
    UNUSABLE( "sso_refused" ),
    /** The person is new and no account could be made, for example because a deleted account had the login name. */
    NOT_CREATED( "sso_refused" ),
    /** The person signed out at the provider before the sign-in here was complete. */
    ENDED( "sso_callback_failed" ),
    /** The accounts could not be read. */
    UNAVAILABLE( "sso_callback_failed" );

    /** The request attribute holding the refusal of the sign-in in progress. */
    public static final String REQUEST_ATTRIBUTE = "sso.refusal";

    private final String code;

    SsoRefusal( final String code ) {
        this.code = code;
    }

    /** The {@code error} code the login page explains. */
    public String code() {
        return code;
    }
}
