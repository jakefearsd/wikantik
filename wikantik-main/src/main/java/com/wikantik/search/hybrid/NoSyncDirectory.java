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
package com.wikantik.search.hybrid;

import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FilterDirectory;

import java.io.IOException;
import java.util.Collection;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A directory that never fsyncs. The HNSW index is disposable (swept at start, rebuilt at boot), so durability buys
 * nothing, and an fsync of a 100 MB+ index on every reload and merge competes with the database for the disk.
 */
final class NoSyncDirectory extends FilterDirectory {

    private final AtomicLong suppressed = new AtomicLong();

    NoSyncDirectory( final Directory in ) {
        super( in );
    }

    @Override
    public void sync( final Collection< String > names ) throws IOException {
        suppressed.addAndGet( names.size() );
    }

    @Override
    public void syncMetaData() throws IOException {
        suppressed.incrementAndGet();
    }

    /** How many sync requests Lucene made and this directory ignored. */
    long suppressedSyncs() {
        return suppressed.get();
    }
}
