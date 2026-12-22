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
package com.wikantik.api.connectors;

import java.util.List;
import java.util.Optional;

/**
 * Encrypted-at-rest storage for connector secrets. Disabled (enabled()==false) when no master key is set.
 *
 * <p>No method throws. A disabled store ignores {@code put} and {@code delete} (with a warning), and answers
 * {@code get} and {@code list} as empty. A storage or decryption failure is logged without the secret and reads as absence.</p>
 */
public interface CredentialStore {
    /** @return whether secrets can be stored and read, that is, a master key is configured */
    boolean enabled();

    /** Stores {@code secret} under {@code name} for the connector, replacing an existing one. */
    void put( String connectorId, String name, String secret );

    /**
     * @return the decrypted secret, for use by connectors only (never to be shown by an admin read); empty if there is none or it cannot be read
     */
    Optional< String > get( String connectorId, String name );

    /** @return the names of the connector's secrets, never their values; a new list the caller may modify */
    List< String > list( String connectorId );

    /** Removes the named secret; does nothing if there is none. */
    void delete( String connectorId, String name );
}
