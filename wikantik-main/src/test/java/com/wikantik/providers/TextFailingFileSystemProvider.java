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

import com.wikantik.api.exceptions.ProviderException;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A real {@link FileSystemProvider} whose text reads can be made to fail with the {@link ProviderException} a real
 * provider throws, for tests of what a read-then-write path does when a page's text cannot be read. Everything else —
 * page info, moves, writes — is the file system provider's own.
 */
public class TextFailingFileSystemProvider extends FileSystemProvider {

    /** Pages whose text read throws. */
    public static final Set< String > FAILING = ConcurrentHashMap.newKeySet();

    /** Pages whose move (as the source of a rename) throws. */
    public static final Set< String > MOVE_FAILING = ConcurrentHashMap.newKeySet();

    @Override
    public void movePage( final String from, final String to ) throws ProviderException {
        if ( MOVE_FAILING.contains( from ) ) {
            throw new ProviderException( "simulated provider failure moving " + from );
        }
        super.movePage( from, to );
    }

    @Override
    public String getPageText( final String page, final int version ) throws ProviderException {
        if ( FAILING.contains( page ) ) {
            throw new ProviderException( "simulated provider failure reading " + page );
        }
        return super.getPageText( page, version );
    }
}
