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
package com.wikantik.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The one plain-HTTP rule of SA-131. */
class CredentialAddressTest {

    @ParameterizedTest
    @ValueSource( strings = { "https://auth.example.com/certs", "HTTPS://auth.example.com/certs", "https://8.8.8.8/", "http://localhost:8089/certs",
            "http://127.0.0.1/certs", "http://127.9.9.9/", "http://[::1]:8089/certs", "http://192.168.5.52:8089/certs", "http://10.0.0.1/certs",
            "http://172.16.0.1/certs", "http://172.31.255.255/", "http://[::ffff:10.0.0.1]/", "http://[fd00::1]/certs", "http://[fc00::1]/",
            "http://docker2.lan:8089/certs", "http://DOCKER2.LAN/certs",
            "http://keycloak:8080/certs", "http://keys.internal/certs", "http://keys.home.arpa/certs", "http://keys.local/certs" } )
    void httpsAnywhereAndHttpInsideAPrivateNetwork( final String address ) {
        assertTrue( CredentialAddress.isAllowed( address ) );
    }

    @ParameterizedTest
    @ValueSource( strings = { "http://auth.example.com/certs", "http://auth.corp.example/", "http://8.8.8.8/certs", "http://0.0.0.0/certs", "http://172.32.0.1/certs",
            "http://169.254.169.254/certs", "http://[fe80::1]/certs", "http://[2001:db8::1]/certs", "http://[fec0::1]/", "http://[::ffff:8.8.8.8]/", "http://docker2.lan.example.com/certs", "http://docker2.lan./certs",
            "http://.lan/", "http://134744072/certs", "http://0x08080808/certs", "http://localhost@evil.com/certs",
            "https://user:pw@auth.example.com/certs", "http:///certs", "https:///certs", "file:///etc/keys", "ftp://localhost/certs",
            "jar:file:/x.jar!/certs", "docker2.lan:8089/certs", "/certs", "", "http://a b/" } )
    void nothingElse( final String address ) {
        assertFalse( CredentialAddress.isAllowed( address ) );
    }

    @Test
    void noAddressIsNotAllowed() {
        assertFalse( CredentialAddress.isAllowed( ( String ) null ) );
    }

    @Test
    void theRefusalNamesTheSettingAndTheRuleAndNotTheAddress() {
        final String said = CredentialAddress.refusal( "wikantik.x.url" );
        assertTrue( said.startsWith( "wikantik.x.url must be https, or http to a private IP address" ), said );
        for ( final String ending : new String[] { ".lan", ".internal", ".local", ".home.arpa", "without a dot" } ) {
            assertTrue( said.contains( ending ), said );
        }
    }
}
