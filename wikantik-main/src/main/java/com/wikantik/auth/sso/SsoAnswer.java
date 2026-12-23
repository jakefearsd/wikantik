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

/** What a request to the callback address turned out to be. */
sealed interface SsoAnswer {

    /** The provider vouches for a person. */
    record SignedIn( SsoAssertion assertion ) implements SsoAnswer { }

    /** The provider reports that no sign-in took place, for example because the person cancelled it. */
    record Cancelled() implements SsoAnswer { }

    /**
     * A sign-out message. Only {@code /sso/backchannel} ends wiki sessions, but the callback address is offered to
     * providers for such messages too, so they get their answer.
     *
     * @param valid     false when the message cannot be believed
     * @param sessionId the provider session it is about, whose assertion this browser session must not keep; may be null
     * @param page      the page to answer with; empty for none
     */
    record SignOut( boolean valid, String sessionId, String page ) implements SsoAnswer { }
}
