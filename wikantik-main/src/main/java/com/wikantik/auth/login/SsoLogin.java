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

/**
 * The single sign-on login a remember-me record came from.
 *
 * @param from    the person's session at the provider
 * @param idToken the ID token of that login, which the provider wants to see before it signs the person out without a
 *                question; null when it was not kept
 */
public record SsoLogin( ProviderSession from, String idToken ) {

    /** Without the token, so that a log line can never hold it. */
    @Override
    public String toString() {
        return "SsoLogin[" + from + ( idToken == null ? ", no ID token]" : ", ID token]" );
    }
}
