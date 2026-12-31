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
package com.wikantik.event;

import com.wikantik.api.core.Engine;
import com.wikantik.core.subsystem.CoreSubsystemBridge;
import com.wikantik.filters.FilterManager;

/**
 * Tells whoever follows page text that a page's stored text changed with no save or delete event to say so
 * ({@code PAGE_STORE_CHANGED}).
 */
public final class PageStoreChanges {

    private PageStoreChanges() {
    }

    /**
     * @param source   the filter manager the followers listen on; null or without listeners: nothing is fired
     * @param pageName the page that changed
     */
    public static void announce( final Engine engine, final FilterManager source, final String pageName ) {
        if ( source != null && WikiEventManager.isListening( source ) ) {
            CoreSubsystemBridge.fromLegacyEngine( engine ).eventBus().fireEvent( source,
                    new WikiPageEvent( engine, WikiPageEvent.PAGE_STORE_CHANGED, pageName ) );
        }
    }
}
