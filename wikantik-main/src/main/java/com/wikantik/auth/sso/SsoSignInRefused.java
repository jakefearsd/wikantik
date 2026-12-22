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

import javax.security.auth.login.FailedLoginException;

/** A sign-in the provider accepted and Wikantik declines; {@link #refusal()} says why. */
class SsoSignInRefused extends FailedLoginException {

    private static final long serialVersionUID = 1L;

    private final SsoRefusal refusal;

    SsoSignInRefused( final SsoRefusal refusal, final String message ) {
        super( message );
        this.refusal = refusal;
    }

    SsoRefusal refusal() {
        return refusal;
    }
}
