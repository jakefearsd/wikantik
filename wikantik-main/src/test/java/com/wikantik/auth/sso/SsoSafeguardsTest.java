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

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.AppenderRef;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the callback address takes from anybody who sends it something, without being harmed. */
class SsoSafeguardsTest {

    private static final String FAILED = SsoTestBrowser.CONTEXT + "/login?error=sso_callback_failed";

    @TempDir
    private Path files;

    /** A few kilobytes may unpack to gigabytes. The size of a message that is not packed is the container's concern. */
    @Test
    void aPackedMessageUnfoldsToAMegabyteAtMost() throws Exception {
        final Properties settings = new Properties();
        settings.setProperty( SSOConfig.PROP_SSO_ENABLED, "true" );
        settings.setProperty( SSOConfig.PROP_SSO_TYPE, "saml" );
        settings.setProperty( SSOConfig.PROP_SAML_IDP_METADATA, SamlTestIdp.writeMetadata( files ).toString() );
        settings.setProperty( SSOConfig.PROP_SAML_SP_ENTITY_ID, "wikantik-sp" );
        settings.setProperty( SSOConfig.PROP_SAML_KEYSTORE_PATH, SamlTestIdp.writeKeystore( files, "JKS" ).toString() );
        settings.setProperty( SSOConfig.PROP_SAML_KEYSTORE_PASSWORD, SamlTestIdp.PASSWORD );
        settings.setProperty( SSOConfig.PROP_SAML_PRIVATE_KEY_PASSWORD, SamlTestIdp.PASSWORD );
        final SsoTestBrowser browser = new SsoTestBrowser( new SSOConfig( settings, "https://wiki.example/sso/callback" ), Map.of() );
        try {
            assertEquals( 200, browser.callback( "GET", Map.of( "SAMLRequest", packedSignOut( 1 << 20 ) ) ).getStatus() );
            assertEquals( FAILED, browser.callback( "GET", Map.of( "SAMLRequest", packedSignOut( ( 1 << 20 ) + 1 ) ) ).getHeader( "Location" ) );
        } finally {
            browser.close();
        }
    }

    /** A request to sign out that is this long when it is unpacked, and good in every other way. */
    private static String packedSignOut( final int length ) throws Exception {
        final String start = "<samlp:LogoutRequest xmlns:samlp=\"urn:oasis:names:tc:SAML:2.0:protocol\" xmlns:saml=\"urn:oasis:names:tc:SAML:2.0:assertion\" "
                + "Version=\"2.0\" ID=\"r\" IssueInstant=\"2026-12-23T12:00:00Z\"><saml:Issuer>" + SamlTestIdp.ENTITY + "</saml:Issuer>";
        final String end = "<samlp:SessionIndex>s</samlp:SessionIndex></samlp:LogoutRequest>";
        final ByteArrayOutputStream packed = new ByteArrayOutputStream();
        try( DeflaterOutputStream out = new DeflaterOutputStream( packed, new Deflater( Deflater.BEST_COMPRESSION, true ) ) ) {
            out.write( ( start + " ".repeat( length - start.length() - end.length() ) + end ).getBytes( StandardCharsets.UTF_8 ) );
        }
        return Base64.getEncoder().encodeToString( packed.toByteArray() );
    }

    /** Dated five minutes ahead, a response is accepted until it is five minutes old. */
    @Test
    void aUsedResponseIsRememberedAsLongAsItIsAccepted() {
        assertEquals( Duration.ofMinutes( 5 ), SamlXml.CLOCK_SKEW, "what clocksMayDifferByFiveMinutes tries out" );
        assertTrue( SamlResponses.REMEMBERED.compareTo( Duration.ofMinutes( 10 ) ) >= 0 );
    }

    /** The address is open to all, so what it reports as an error may be anybody's text. */
    @Test
    void aReportedErrorIsOneShortLineInTheLog() throws Exception {
        final List< String > lines = new CopyOnWriteArrayList<>();
        final AbstractAppender appender = new AbstractAppender( "sso-safeguards", null, null, true, Property.EMPTY_ARRAY ) {
            @Override
            public void append( final LogEvent event ) {
                lines.add( event.getMessage().getFormattedMessage() );
            }
        };
        appender.start();
        final String name = OidcSsoClient.class.getName();
        final LoggerContext context = ( LoggerContext ) LogManager.getContext( false );
        final LoggerConfig logger = LoggerConfig.newBuilder().setAdditivity( false ).setLevel( Level.WARN ).setLoggerName( name )
                .setIncludeLocation( "false" ).setRefs( new AppenderRef[ 0 ] ).setConfig( context.getConfiguration() ).build();
        logger.addAppender( appender, Level.WARN, null );
        context.getConfiguration().addLogger( name, logger );
        context.updateLoggers();
        try( OidcTestProvider provider = new OidcTestProvider() ) {
            final Properties settings = new Properties();
            settings.setProperty( SSOConfig.PROP_SSO_ENABLED, "true" );
            settings.setProperty( SSOConfig.PROP_SSO_TYPE, "oidc" );
            settings.setProperty( SSOConfig.PROP_OIDC_DISCOVERY_URI, provider.discoveryUri() );
            settings.setProperty( SSOConfig.PROP_OIDC_CLIENT_ID, OidcTestProvider.CLIENT );
            settings.setProperty( SSOConfig.PROP_OIDC_CLIENT_SECRET, OidcTestProvider.SECRET );
            final SsoTestBrowser browser = new SsoTestBrowser( new SSOConfig( settings, "https://wiki.example/sso/callback" ), Map.of() );
            browser.callback( "GET", Map.of( "error", "access_denied\r\n2026-12-23 ERROR forged\u001b[31m \u2028" + "x".repeat( 5_000 ) ) );
            browser.close();
        } finally {
            context.getConfiguration().removeLogger( name );
            context.updateLoggers();
            appender.stop();
        }
        assertEquals( 1, lines.size(), lines.toString() );
        final String text = lines.getFirst().substring( lines.getFirst().indexOf( "access_denied" ) );
        assertTrue( text.startsWith( "access_denied??2026-12-23 ERROR forged?[31m ?xxx" ), text );
        assertEquals( 100, text.length() );
    }
}
