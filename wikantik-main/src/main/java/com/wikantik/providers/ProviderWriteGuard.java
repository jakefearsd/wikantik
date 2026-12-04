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
import com.wikantik.jdbc.guard.WriteGuards;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.sql.SQLException;

/**
 *  Asks the installed {@link com.wikantik.jdbc.guard.WriteGuard} whether this process may still write, as the last
 *  step before a page or attachment file is put in place. With no guard installed (single mode) it never refuses.
 */
final class ProviderWriteGuard {

    private static final Logger LOG = LogManager.getLogger( ProviderWriteGuard.class );

    private ProviderWriteGuard() {}

    /**
     *  @param what what is about to be written, for the log and the message
     *  @throws ProviderException when the guard is closed
     */
    static void check( final String what ) throws ProviderException {
        try {
            WriteGuards.current().check( what );
        } catch( final SQLException e ) {
            LOG.warn( "Write refused by the write guard: {}", what );
            throw new ProviderException( "write refused: " + what, e );
        }
    }
}
