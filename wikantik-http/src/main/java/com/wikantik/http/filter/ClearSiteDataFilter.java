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
 * Clear-Site-Data: asks the browser to drop what this wiki stored in it, on sign-out. Not {@code "cookies"}: a browser
 * clears those for the whole registrable domain, which would sign the person out of every other product on it. The
 * wiki ends its own session and expires its own remember-me cookie itself.
 */
public class ClearSiteDataFilter extends SingleValueHeaderFilter {

    public ClearSiteDataFilter() {
        super( "Clear-Site-Data", "CSDValue", "\"storage\"" );
    }
}
