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

import org.opensaml.core.xml.XMLObject;
import org.opensaml.core.xml.config.XMLObjectProviderRegistrySupport;
import org.opensaml.core.xml.io.MarshallingException;
import org.opensaml.core.xml.util.XMLObjectSupport;
import org.opensaml.saml.common.xml.SAMLConstants;
import org.opensaml.saml.saml2.common.SAML2Support;
import org.opensaml.saml.saml2.core.Issuer;
import org.springframework.security.saml2.core.OpenSamlInitializationService;
import org.w3c.dom.Document;

import javax.xml.namespace.QName;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;

/** Reading and writing SAML messages and metadata with OpenSAML. */
final class SamlXml {

    static final String POST = SAMLConstants.SAML2_POST_BINDING_URI;
    static final String REDIRECT = SAMLConstants.SAML2_REDIRECT_BINDING_URI;

    /** How far the provider's clock may be off. */
    static final Duration CLOCK_SKEW = Duration.ofMinutes( 5 );

    private static final SecureRandom RANDOM = new SecureRandom();

    static {
        OpenSamlInitializationService.initialize();
    }

    private SamlXml() {
    }

    /** Loads OpenSAML, so a missing library shows when the wiki starts and not at the first sign-in. */
    static void initialize() {
        // the static block above has done it
    }

    @SuppressWarnings( "unchecked" )
    static < T extends XMLObject > T make( final QName element ) {
        return ( T ) XMLObjectSupport.buildXMLObject( element );
    }

    /** Reads a document; OpenSAML's parser refuses one with a document type, and so with entities. */
    static XMLObject read( final InputStream in ) throws Exception {
        return XMLObjectSupport.unmarshallFromInputStream( XMLObjectProviderRegistrySupport.getParserPool(), in );
    }

    /** Reads a message as it was sent, in the encoding it declares. */
    static XMLObject read( final byte[] xml ) {
        try( InputStream in = new ByteArrayInputStream( xml ) ) {
            return read( in );
        } catch( final IOException e ) {
            throw new java.io.UncheckedIOException( e );
        } catch( final Exception e ) {
            throw new IllegalArgumentException( "The SAML message cannot be read", e );
        }
    }

    /** The text of a message that was read from these bytes, for a reader that takes text: without the declared encoding. */
    static String text( final XMLObject message, final byte[] xml ) {
        final Document document = message.getDOM().getOwnerDocument();
        // What the first bytes look like: UTF-16 with its byte order, or UTF-8, which then may be corrected by what is declared.
        final String seen = document.getInputEncoding();
        final String encoding = document.getXmlEncoding() == null || seen != null && seen.startsWith( "UTF-16" ) ? seen : document.getXmlEncoding();
        final String text = new String( xml, encoding == null ? StandardCharsets.UTF_8 : Charset.forName( encoding ) );
        return text.replaceFirst( "^\\uFEFF?(?s:<\\?xml\\s.*?\\?>)?", "" );
    }

    static String write( final XMLObject object ) {
        try {
            return net.shibboleth.shared.xml.SerializeSupport.nodeToString( XMLObjectSupport.marshall( object ) );
        } catch( final MarshallingException e ) {
            throw new IllegalStateException( "The SAML message cannot be written", e );
        }
    }

    /** False when the metadata or the message has a time limit that has passed. */
    static boolean isInTime( final XMLObject object ) {
        return SAML2Support.isValid( object );
    }

    static String newId() {
        final byte[] random = new byte[20];
        RANDOM.nextBytes( random );
        return "_" + HexFormat.of().formatHex( random );
    }

    static Issuer issuer( final String entityId ) {
        final Issuer issuer = make( Issuer.DEFAULT_ELEMENT_NAME );
        issuer.setValue( entityId );
        return issuer;
    }
}
