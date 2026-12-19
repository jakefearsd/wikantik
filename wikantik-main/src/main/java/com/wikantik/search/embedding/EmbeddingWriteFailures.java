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
package com.wikantik.search.embedding;

import java.sql.BatchUpdateException;
import java.sql.SQLException;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Describes a failed embedding write for the log without the statement. The driver's batch failure message quotes
 * the whole batch SQL with its bound values, a 1,024-float vector included (about 49 KB a line, 63 % of the log
 * bytes in a 2026-12-18 soak); what is kept is the SQLState and the server's own error message.
 */
final class EmbeddingWriteFailures {

    /** SQLState {@code foreign_key_violation}: the only foreign key on the upsert is {@code chunk_id}. */
    static final String FOREIGN_KEY_VIOLATION = "23503";

    private static final int MAX_MESSAGE = 500;

    private EmbeddingWriteFailures() {
    }

    /** The SQLState of the failure: the exception's own, else the first one in its chain. */
    static String sqlState( final SQLException e ) {
        for ( SQLException s = e; s != null; s = s.getNextException() ) {
            if ( s.getSQLState() != null ) {
                return s.getSQLState();
            }
        }
        return "unknown";
    }

    /**
     * A newer save of the page deleted these chunks while their vectors were computed: their successors are
     * re-embedded by that save, so this write has nothing left to do.
     */
    static boolean chunksReplaced( final SQLException e ) {
        return FOREIGN_KEY_VIOLATION.equals( sqlState( e ) );
    }

    /**
     * The same failure without the statement: the server's message (the batch's next exception, which never quotes
     * the SQL), cut to {@value #MAX_MESSAGE} characters, with the SQLState, the vendor code and the original stack.
     */
    static SQLException withoutStatement( final SQLException e ) {
        final SQLException server = e instanceof BatchUpdateException && e.getNextException() != null
            ? e.getNextException() : e;
        String message = e instanceof BatchUpdateException && server == e
            ? "batch update aborted" : String.valueOf( server.getMessage() );
        if ( message.length() > MAX_MESSAGE ) {
            message = message.substring( 0, MAX_MESSAGE ) + "...";
        }
        final SQLException safe = new SQLException( message, sqlState( e ), e.getErrorCode() );
        safe.setStackTrace( e.getStackTrace() );
        return safe;
    }

    /** The distinct page names of the rows, for the log: usually one page. */
    static String pages( final Collection< EmbeddingRowStore.ChunkRow > rows ) {
        final Set< String > names = new LinkedHashSet<>();
        for ( final EmbeddingRowStore.ChunkRow row : rows ) {
            names.add( row.pageName() );
        }
        return names.isEmpty() ? "(none)" : String.join( ",", names );
    }
}
