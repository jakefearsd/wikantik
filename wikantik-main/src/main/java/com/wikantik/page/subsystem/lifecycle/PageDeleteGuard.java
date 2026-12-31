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
package com.wikantik.page.subsystem.lifecycle;

import com.wikantik.api.exceptions.ProviderException;

/**
 * Asked by {@link DefaultPageRepository} before it destroys page text. A refusal is a {@link ProviderException}
 * thrown before anything has been changed.
 */
public interface PageDeleteGuard {

    /** Refuses nothing and reads nothing. */
    PageDeleteGuard NONE = new PageDeleteGuard() {
        @Override
        public void beforePageDelete( final String pageName ) {
            // nothing is protected
        }

        @Override
        public void beforeVersionDelete( final String pageName, final int version ) {
            // nothing is protected
        }
    };

    /** The page, every version of it and its attachments are about to be deleted. */
    void beforePageDelete( String pageName ) throws ProviderException;

    /** One version of the page is about to be deleted; {@code version} may be the provider's "latest" value. */
    void beforeVersionDelete( String pageName, int version ) throws ProviderException;
}
