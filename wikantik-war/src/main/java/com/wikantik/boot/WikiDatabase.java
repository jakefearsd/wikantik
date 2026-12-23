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
package com.wikantik.boot;

import org.apache.catalina.Context;
import org.apache.tomcat.dbcp.dbcp2.BasicDataSourceFactory;
import org.apache.tomcat.util.descriptor.web.ContextResource;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.PropertySource;

/**
 * The wiki's one connection pool, bound in JNDI as {@code jdbc/WikiDatabase}, where the wiki looks it up (the
 * {@code wikantik.datasource} setting). The {@code POSTGRES_*} environment variables say which database.
 */
final class WikiDatabase {

    private WikiDatabase() {
    }

    static void bind( final Context context, final ConfigurableEnvironment environment ) {
        // Such as "sslmode=verify-full&sslrootcert=/path/ca.crt".
        final String options = value( environment, "POSTGRES_URL_OPTIONS", "" );
        final ContextResource pool = new ContextResource();
        pool.setName( "jdbc/WikiDatabase" );
        pool.setAuth( "Container" );
        pool.setType( "javax.sql.DataSource" );
        pool.setProperty( "factory", BasicDataSourceFactory.class.getName() );
        pool.setProperty( "driverClassName", "org.postgresql.Driver" );
        pool.setProperty( "url", "jdbc:postgresql://" + value( environment, "POSTGRES_HOST", "db" )
                + ":" + value( environment, "POSTGRES_PORT", "5432" )
                + "/" + value( environment, "POSTGRES_DB", "wikantik" ) + ( options.isEmpty() ? "" : "?" + options ) );
        pool.setProperty( "username", value( environment, "POSTGRES_USER", "wikantik" ) );
        pool.setProperty( "password", value( environment, "POSTGRES_PASSWORD", "" ) );
        pool.setProperty( "maxTotal", value( environment, "POSTGRES_POOL_MAX_TOTAL", "90" ) );
        pool.setProperty( "maxIdle", value( environment, "POSTGRES_POOL_MAX_IDLE", "30" ) );
        pool.setProperty( "maxWaitMillis", "5000" );
        pool.setProperty( "connectionProperties", "connectTimeout=10;socketTimeout=300;tcpKeepAlive=true" );
        pool.setProperty( "validationQuery", "SELECT 1" );
        pool.setProperty( "testOnBorrow", "false" );
        pool.setProperty( "testWhileIdle", "true" );
        pool.setProperty( "timeBetweenEvictionRunsMillis", "30000" );
        context.getNamingResources().addResource( pool );
    }

    /** The value exactly as given: the environment's own {@code getProperty} would expand a password holding "${...}". */
    private static String value( final ConfigurableEnvironment environment, final String name, final String fallback ) {
        for ( final PropertySource< ? > source : environment.getPropertySources() ) {
            final Object value = source.getProperty( name );
            if ( value != null ) {
                return value.toString();
            }
        }
        return fallback;
    }
}
