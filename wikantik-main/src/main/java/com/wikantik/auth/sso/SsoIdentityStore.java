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
package com.wikantik.auth.sso;

import com.wikantik.WikiEngine;
import com.wikantik.api.core.Engine;
import com.wikantik.jdbc.JdbcSupport;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.Optional;

/**
 * Which account an identity provider's person signs in to: the {@code sso_identity} table (V105), one owner per issuer
 * and subject. Rows follow a renamed account and go with a deleted one (foreign key).
 */
public final class SsoIdentityStore extends JdbcSupport {

    private static final Logger LOG = LogManager.getLogger( SsoIdentityStore.class );

    /**
     * The owner of an identity.
     *
     * @param loginName   the account's current login name
     * @param linkSubject the account's {@code sso.subject} when the identity was stored
     */
    public record Link( String loginName, String linkSubject ) { }

    /** @param ds the wiki datasource */
    public SsoIdentityStore( final DataSource ds ) {
        super( ds );
    }

    /** Builds the store and registers it on {@code engine}; without a datasource nothing is registered. */
    public static void wire( final WikiEngine engine, final DataSource ds ) {
        if( ds != null ) {
            engine.setManager( SsoIdentityStore.class, new SsoIdentityStore( ds ) );
        }
    }

    /** The store wired on {@code engine}, or null when not wired or {@code engine} is not a {@link WikiEngine}. */
    static SsoIdentityStore on( final Engine engine ) {
        if( !( engine instanceof WikiEngine we ) || we.serviceRegistry() == null ) {
            return null;
        }
        return we.serviceRegistry().get( SsoIdentityStore.class );
    }

    @Override
    protected Logger log() {
        return LOG;
    }

    /** The owner of this identity, or empty when it is not known yet. */
    public Optional< Link > find( final String issuer, final String subject ) throws SQLException {
        return queryOne( "SELECT login_name, link_subject FROM sso_identity WHERE issuer = ? AND subject = ?", ps -> {
            ps.setString( 1, issuer );
            ps.setString( 2, subject );
        }, rs -> new Link( rs.getString( 1 ), rs.getString( 2 ) ) );
    }

    /** Stores the identity's owner unless it has one already; true when a row was inserted. The account must exist. */
    public boolean link( final String issuer, final String subject, final String loginName, final String linkSubject )
            throws SQLException {
        return update( "INSERT INTO sso_identity (issuer, subject, login_name, link_subject) VALUES (?, ?, ?, ?) "
                + "ON CONFLICT (issuer, subject) DO NOTHING", ps -> {
            ps.setString( 1, issuer );
            ps.setString( 2, subject );
            ps.setString( 3, loginName );
            ps.setString( 4, linkSubject );
        } ) > 0;
    }

    /** Forgets this identity. */
    public void unlink( final String issuer, final String subject ) throws SQLException {
        update( "DELETE FROM sso_identity WHERE issuer = ? AND subject = ?", ps -> {
            ps.setString( 1, issuer );
            ps.setString( 2, subject );
        } );
    }
}
