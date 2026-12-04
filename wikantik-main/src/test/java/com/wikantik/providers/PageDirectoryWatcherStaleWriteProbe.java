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
package com.wikantik.providers;

import com.wikantik.api.core.Engine;
import com.wikantik.cache.CachingManager;

/** Lets tests in other packages reach the package-private {@link PageDirectoryWatcher} constructor. */
public final class PageDirectoryWatcherStaleWriteProbe {

    private PageDirectoryWatcherStaleWriteProbe() {
    }

    /** Builds a watcher over {@code provider} and runs its external-change handling for {@code page}. */
    public static boolean processExternalChange( final Engine engine, final AbstractFileProvider provider,
                                                 final String page ) {
        final PageDirectoryWatcher w = new PageDirectoryWatcher( engine, 1, provider,
                org.mockito.Mockito.mock( CachingManager.class ) );
        return w.processExternalChange( page );
    }
}
