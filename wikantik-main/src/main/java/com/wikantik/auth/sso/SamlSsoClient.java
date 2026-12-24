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

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.opensaml.core.xml.XMLObject;
import org.opensaml.saml.common.SAMLVersion;
import org.opensaml.saml.saml2.core.AuthnRequest;
import org.opensaml.saml.saml2.core.Issuer;
import org.opensaml.saml.saml2.core.LogoutRequest;
import org.opensaml.saml.saml2.core.NameIDType;
import org.opensaml.saml.saml2.core.Response;
import org.opensaml.xmlsec.SignatureSigningParameters;
import org.opensaml.xmlsec.crypto.XMLSigningUtil;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterOutputStream;

/**
 * Signs in through a SAML identity provider with the web browser sign-on profile. {@link SamlResponses} checks what
 * comes back, {@link SamlSignOut} answers when the provider wants a sign-out. The library it needs is not part of the
 * wiki as delivered; see SingleSignOn.md.
 */
final class SamlSsoClient implements SsoClient {

    static final String NAME = "SAML2Client";

    /**
     * The name a request gives the wiki. It is the one of the library that built these requests before; providers do not
     * act on it, but some show it or have it in their records.
     */
    private static final String PROVIDER_NAME = "pac4j-saml";

    /** How long the wiki waits for metadata that is read from an address. */
    private static final int METADATA_MILLIS = 2_500;

    /** The most a compressed message may unfold to. */
    private static final int MAX_MESSAGE = 1 << 20;

    /**
     * The settings.
     *
     * @param callback     the wiki's address for assertions
     * @param binding      how a request travels to the provider
     * @param metadataPath the file with the service provider metadata; blank or null for none
     */
    record Settings( String entityId, String callback, String binding, String keystorePath, String keystorePassword,
                     String privateKeyPassword, String metadataPath ) {

        /** Without the passwords. */
        @Override
        public String toString() {
            return "Settings[" + entityId + "]";
        }
    }

    /** What the first sign-in makes of the settings. */
    private record Wiki( SamlKeys keys, SamlServiceProvider described, SamlResponses responses ) { }

    private final Settings settings;
    private final ProviderDocument< SamlIdentityProvider > provider;
    private Wiki made;

    SamlSsoClient( final Settings settings, final String providerMetadata ) {
        SamlXml.initialize();
        if( settings.keystorePath() == null || settings.keystorePath().isBlank() ) {
            throw new IllegalArgumentException( SSOConfig.PROP_SAML_KEYSTORE_PATH + " is not set" );
        }
        this.settings = settings;
        this.provider = new ProviderDocument<>( providerMetadata, METADATA_MILLIS, METADATA_MILLIS, SamlIdentityProvider::read,
                SamlIdentityProvider::isInTime );
    }

    @Override
    public String name() {
        return NAME;
    }

    /** Once: the keystore and the metadata files are read at the first sign-in, like the provider's metadata. */
    private synchronized Wiki wiki() {
        if( made == null ) {
            final SamlKeys keys = SamlKeys.load( settings.keystorePath(), settings.keystorePassword(), settings.privateKeyPassword() );
            final String file = settings.metadataPath();
            final SamlServiceProvider described = SamlServiceProvider.describe( settings.entityId(), settings.callback(), keys,
                    file == null || file.isBlank() ? null : SsoFiles.path( file ) );
            made = new Wiki( keys, described, new SamlResponses( described, keys ) );
        }
        return made;
    }

    // ---- to the provider

    @Override
    public Optional< String > start( final HttpServletRequest request, final HttpServletResponse response ) {
        SsoClient.requireBrowser( request );
        final SamlIdentityProvider idp = provider.get();
        final Wiki wiki = wiki();
        final String address = idp.signOnAddress( settings.binding() );
        response.setHeader( "Cache-control", "no-cache, no-store" );
        response.setHeader( "Pragma", "no-cache" );
        if( SamlXml.POST.equals( settings.binding() ) ) {
            return Optional.empty();
        }
        if( !SamlXml.REDIRECT.equals( settings.binding() ) ) {
            throw new IllegalStateException( SSOConfig.PROP_SAML_AUTHN_REQUEST_BINDING + " is not a binding the wiki can use" );
        }
        final String query = "SAMLRequest=" + encoded( deflated( SamlXml.write( authnRequest( address, wiki.described() ) ) ) )
                + "&RelayState=" + encoded( settings.callback() );
        final boolean signed = wiki.described().signsRequests() || Boolean.TRUE.equals( idp.role().getWantAuthnRequestsSigned() );
        return Optional.of( address + ( address.indexOf( '?' ) < 0 ? "?" : "&" )
                + ( signed ? signed( query, wiki.described().signing( wiki.keys() ) ) : query ) );
    }

    /** The signature covers the algorithm's name too. */
    private static String signed( final String query, final SignatureSigningParameters signing ) {
        final String covered = query + "&SigAlg=" + encoded( signing.getSignatureAlgorithm() );
        return covered + "&Signature=" + encoded( signature( covered, signing ) );
    }

    private static AuthnRequest authnRequest( final String address, final SamlServiceProvider wiki ) {
        final AuthnRequest request = SamlXml.make( AuthnRequest.DEFAULT_ELEMENT_NAME );
        request.setID( SamlXml.newId() );
        request.setIssueInstant( Instant.now() );
        request.setVersion( SAMLVersion.VERSION_20 );
        request.setDestination( address );
        request.setForceAuthn( false );
        request.setIsPassive( false );
        request.setProviderName( PROVIDER_NAME );
        request.setAssertionConsumerServiceURL( wiki.consumer().getLocation() );
        request.setProtocolBinding( wiki.consumer().getBinding() );
        final Issuer issuer = SamlXml.issuer( wiki.entityId() );
        issuer.setFormat( NameIDType.ENTITY );
        request.setIssuer( issuer );
        return request;
    }

    private static String signature( final String query, final SignatureSigningParameters signing ) {
        try {
            return Base64.getEncoder().encodeToString( XMLSigningUtil.signWithURI( signing.getSigningCredential(), signing.getSignatureAlgorithm(),
                    query.getBytes( StandardCharsets.UTF_8 ) ) );
        } catch( final org.opensaml.security.SecurityException e ) {
            throw new IllegalStateException( "The SAML request cannot be signed", e );
        }
    }

    private static String encoded( final String value ) {
        return URLEncoder.encode( value, StandardCharsets.UTF_8 );
    }

    private static String deflated( final String xml ) {
        final Deflater raw = new Deflater( Deflater.DEFAULT_COMPRESSION, true );
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        try( DeflaterOutputStream deflating = new DeflaterOutputStream( out, raw ) ) {
            deflating.write( xml.getBytes( StandardCharsets.UTF_8 ) );
        } catch( final IOException e ) {
            throw new java.io.UncheckedIOException( e );
        } finally {
            raw.end();
        }
        return Base64.getEncoder().encodeToString( out.toByteArray() );
    }

    // ---- from the provider

    @Override
    public SsoAnswer finish( final HttpServletRequest request ) {
        final SamlIdentityProvider idp = provider.get();
        final Wiki wiki = wiki();
        final SamlRedirect redirect = "POST".equalsIgnoreCase( request.getMethod() ) ? null : SamlRedirect.read( request.getQueryString() );
        final String sent = redirect != null ? redirect.message()
                : Optional.ofNullable( request.getParameter( "SAMLResponse" ) ).orElseGet( () -> request.getParameter( "SAMLRequest" ) );
        if( sent == null || sent.isBlank() ) {
            throw new IllegalArgumentException( "The answer holds no SAML message" );
        }
        final byte[] packed = Base64.getMimeDecoder().decode( sent );
        final byte[] xml = redirect != null ? inflated( packed ) : packed;
        final XMLObject message = SamlXml.read( xml );
        if( message instanceof LogoutRequest signOut ) {
            return new SamlSignOut( idp, wiki.described(), wiki.keys() ).answer( signOut, redirect,
                    redirect != null ? redirect.relayState() : request.getParameter( "RelayState" ) );
        }
        if( redirect != null || !( message instanceof Response answer ) ) {
            throw new IllegalArgumentException( "The SAML message is not an answer to a sign-in" );
        }
        return new SsoAnswer.SignedIn( wiki.responses().check( answer, SamlXml.text( message, xml ), idp ) );
    }

    private static byte[] inflated( final byte[] packed ) {
        final Inflater raw = new Inflater( true );
        final ByteArrayOutputStream out = new ByteArrayOutputStream() {
            @Override
            public synchronized void write( final byte[] b, final int from, final int length ) {
                if( size() + length > MAX_MESSAGE ) {
                    throw new IllegalArgumentException( "The SAML message is too large" );
                }
                super.write( b, from, length );
            }
        };
        try( InflaterOutputStream inflating = new InflaterOutputStream( out, raw ) ) {
            inflating.write( packed );
        } catch( final IOException e ) {
            throw new IllegalArgumentException( "The SAML message cannot be unpacked", e );
        } finally {
            raw.end();
        }
        return out.toByteArray();
    }
}
