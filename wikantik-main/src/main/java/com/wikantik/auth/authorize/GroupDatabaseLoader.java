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
package com.wikantik.auth.authorize;

import com.wikantik.api.core.Engine;
import com.wikantik.api.exceptions.NoRequiredPropertyException;
import com.wikantik.auth.WikiSecurityException;
import com.wikantik.core.subsystem.CoreSubsystemBridge;
import com.wikantik.util.ClassUtil;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Properties;
import java.util.function.Consumer;

import static com.wikantik.auth.authorize.GroupManager.PROP_GROUPDATABASE;

/**
 * Instantiates and initializes the {@link GroupDatabase} named by {@code wikantik.groupdatabase} (default
 * {@link JDBCGroupDatabase}) for {@link DefaultGroupManager#getGroupDatabase()}.
 *
 * <p>Why it exists: building the back end by reflection, with its two distinct failure messages, is a step of its
 * own, apart from the manager's group cache. The invariant, kept from the original code: the new instance is handed
 * to {@code publish} <em>before</em> its {@code initialize} runs, so a database whose initialization fails stays
 * published to the manager exactly as before. Logs go to the manager's logger.</p>
 */
final class GroupDatabaseLoader {

    private static final Logger LOG = LogManager.getLogger( DefaultGroupManager.class );

    private GroupDatabaseLoader() {
    }

    /**
     * Builds the configured group database, passes it to {@code publish}, then initializes it.
     *
     * @throws WikiSecurityException if the class cannot be instantiated or a required property is missing
     */
    static void load( final Engine engine, final Consumer< GroupDatabase > publish ) throws WikiSecurityException {
        String dbClassName = "<unknown>";
        String dbInstantiationError = null;
        Throwable cause = null;
        try {
            final Properties props = CoreSubsystemBridge.fromLegacyEngine( engine ).properties().asProperties();
            dbClassName = props.getProperty( PROP_GROUPDATABASE );
            if( dbClassName == null ) {
                dbClassName = JDBCGroupDatabase.class.getName();
            }
            LOG.info( "Attempting to load group database class {}", dbClassName );
            final GroupDatabase groupDatabase = ClassUtil.buildInstance( "com.wikantik.auth.authorize", dbClassName );
            publish.accept( groupDatabase );
            groupDatabase.initialize( engine, CoreSubsystemBridge.fromLegacyEngine( engine ).properties().asProperties() );
            LOG.info( "Group database initialized." );
        } catch( final ReflectiveOperationException e ) {
            // LOG.error justified: without its group database the wiki cannot resolve groups and does not start
            LOG.error( "UserDatabase {} cannot be instantiated", dbClassName, e );
            dbInstantiationError = "Access GroupDatabase class " + dbClassName + " denied";
            cause = e;
        } catch( final NoRequiredPropertyException e ) {
            // LOG.error justified: without its group database the wiki cannot resolve groups and does not start
            LOG.error( "Missing property: {}.", e.getMessage() );
            dbInstantiationError = "Missing property: " + e.getMessage();
            cause = e;
        }

        if( dbInstantiationError != null ) {
            throw new WikiSecurityException( dbInstantiationError + " Cause: " + cause.getMessage(), cause );
        }
    }
}
