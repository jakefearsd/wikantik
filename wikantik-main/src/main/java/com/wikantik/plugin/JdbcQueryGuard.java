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
package com.wikantik.plugin;

import com.wikantik.api.exceptions.PluginException;
import org.apache.commons.lang3.StringUtils;

import java.util.Locale;
import java.util.Set;

/**
 * The SQL text screen of {@link JDBCPlugin}: page-authored SQL must be a single read-only SELECT. This is one layer of
 * defence only; the plugin's kill switch and admin gate run before any SQL reaches this class and must stay in
 * {@link JDBCPlugin#execute}.
 */
final class JdbcQueryGuard {

    private static final String DEFAULT_SQL = "select 1";

    /** SQL keywords that are forbidden in user-supplied queries to prevent data modification or information leakage. */
    private static final Set< String > FORBIDDEN_SQL_KEYWORDS = Set.of(
            "insert", "update", "delete", "drop", "alter", "create", "truncate",
            "grant", "revoke", "exec", "execute", "call", "merge", "into",
            "union", "information_schema", "pg_catalog", "sys.", "sysobjects"
    );

    private JdbcQueryGuard() {
    }

    /**
     * Validates the SQL parameter and returns a normalized query.
     * Rejects queries containing DML/DDL keywords and multiple statements.
     *
     * @param sqlParam the {@code sql} plugin parameter; blank means {@code select 1}
     * @return the trimmed query
     * @throws PluginException if the query is not a single plain SELECT
     */
    static String validate( final String sqlParam ) throws PluginException {
        final String sql = StringUtils.defaultIfBlank( sqlParam, DEFAULT_SQL ).trim();
        final String lowerSql = sql.toLowerCase( Locale.ROOT );

        if ( !lowerSql.startsWith( "select" ) ) {
            throw new PluginException( "Only SELECT queries are allowed. Query must start with 'SELECT'." );
        }

        // Reject multiple statements (semicolons anywhere except trailing)
        final String trimmed = sql.endsWith( ";" ) ? sql.substring( 0, sql.length() - 1 ) : sql;
        if ( trimmed.contains( ";" ) ) {
            throw new PluginException( "Multiple SQL statements are not allowed." );
        }

        // Reject queries containing dangerous SQL keywords
        for ( final String keyword : FORBIDDEN_SQL_KEYWORDS ) {
            if ( lowerSql.contains( keyword ) ) {
                throw new PluginException( "Query contains forbidden keyword: " + keyword );
            }
        }

        // Reject comment sequences that could hide injected SQL
        if ( lowerSql.contains( "--" ) || lowerSql.contains( "/*" ) ) {
            throw new PluginException( "SQL comments are not allowed in queries." );
        }

        return sql;
    }
}
