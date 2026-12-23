/*
 * Copyright 2025 The Apache Software Foundation.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.wikantik.http.filter;

/**
 * Referrer-Policy: Controls the amount of referrer information sent with
 * requests, enhancing privacy and security.
 *
 * <p>The init-param name {@code ReferrerPolicyPValue} (double P) is a historical
 * typo, kept because registrations and settings name it.</p>
 */
public class ReferrerPolicyFilter extends SingleValueHeaderFilter {

    public ReferrerPolicyFilter() {
        super( "Referrer-Policy", "ReferrerPolicyPValue", "no-referrer-when-downgrade" );
    }
}
