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

import net.shibboleth.shared.xml.impl.BasicParserPool;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.opensaml.core.config.InitializationService;
import org.opensaml.core.xml.XMLObject;
import org.opensaml.core.xml.config.XMLObjectProviderRegistrySupport;
import org.opensaml.core.xml.util.XMLObjectSupport;
import org.opensaml.saml.common.SignableSAMLObject;
import org.opensaml.saml.saml2.core.Assertion;
import org.opensaml.saml.saml2.core.NameID;
import org.opensaml.saml.saml2.core.Response;
import org.opensaml.saml.saml2.encryption.Encrypter;
import org.opensaml.security.x509.BasicX509Credential;
import org.opensaml.xmlsec.encryption.support.DataEncryptionParameters;
import org.opensaml.xmlsec.encryption.support.EncryptionConstants;
import org.opensaml.xmlsec.encryption.support.KeyEncryptionParameters;
import org.opensaml.xmlsec.signature.Signature;
import org.opensaml.xmlsec.signature.support.SignatureConstants;
import org.opensaml.xmlsec.signature.support.Signer;

import java.io.ByteArrayInputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Date;
import java.util.UUID;

/**
 * A SAML identity provider on paper: its metadata, and the responses it would have the browser post. Every value can be
 * bent by a test before {@link #post} writes and signs the message.
 */
final class SamlTestIdp {

    static final String ENTITY = "https://idp.example/realms/saml";
    static final String SSO_ADDRESS = "https://idp.example/realms/saml/protocol/saml";
    static final String PASSWORD = "changeit";

    /** A key with a certificate signed by itself. */
    record Identity( KeyPair keys, X509Certificate certificate ) {
        String pem() {
            try {
                return Base64.getEncoder().encodeToString( certificate.getEncoded() );
            } catch( final java.security.cert.CertificateEncodingException e ) {
                throw new IllegalStateException( e );
            }
        }
    }

    static final Identity KEY = identity( "idp" );
    static final Identity STRANGER = identity( "stranger" );
    static final Identity WIKI = identity( "wiki" );
    static final Identity EC_WIKI = identity( "wiki", "EC", 256 );
    static final Identity EC_384_WIKI = identity( "wiki", "EC", 384 );

    String destination;
    String recipient;
    String audience = "wikantik-sp";
    String responseIssuer = ENTITY;
    String assertionIssuer = ENTITY;
    String status = "urn:oasis:names:tc:SAML:2.0:status:Success";
    String responseId = id();
    String assertionId = id();
    String inResponseTo = "a-request";
    Instant issued = Instant.now();
    Instant assertionIssued = Instant.now();
    Instant notBefore = Instant.now().minusSeconds( 10 );
    Instant notOnOrAfter = Instant.now().plusSeconds( 60 );
    Instant confirmedUntil = Instant.now().plusSeconds( 60 );
    Instant sessionEnds = Instant.now().plusSeconds( 36_000 );
    /** Replaces the whole subject confirmation. */
    String confirmation;
    /** Replaces the whole conditions element. */
    String conditions;
    String nameId = "alice-name-id";
    /** Null: the statement about the sign-in names no session. */
    String sessionIndex = "idp-session";
    String attributes = attribute( "username", null, "alice" ) + attribute( "urn:oid:0.9.2342.19200300.100.1.3", "email", "alice@example.com" )
            + attribute( "groups", "groups", " one ", "two" );
    /** Assertions that go into the response before and after this one; each is signed as this one is. */
    SamlTestIdp before;
    SamlTestIdp after;
    /** False: the assertion says nothing about a sign-in. */
    boolean statesSignIn = true;
    boolean signResponse;
    boolean signAssertion = true;
    boolean encryptAssertion;
    boolean encryptNameId;
    Identity signer = KEY;

    static {
        try {
            InitializationService.initialize();
        } catch( final org.opensaml.core.config.InitializationException e ) {
            throw new IllegalStateException( e );
        }
    }

    SamlTestIdp( final String acs ) {
        destination = acs;
        recipient = acs;
    }

    static String id() {
        return "_" + UUID.randomUUID();
    }

    private static Identity identity( final String name ) {
        return identity( name, "RSA", 2048 );
    }

    private static Identity identity( final String name, final String kind, final int bits ) {
        try {
            final KeyPairGenerator generator = KeyPairGenerator.getInstance( kind );
            generator.initialize( bits );
            final KeyPair keys = generator.generateKeyPair();
            final X500Name subject = new X500Name( "CN=" + name );
            final Instant now = Instant.now();
            return new Identity( keys, new JcaX509CertificateConverter().getCertificate(
                    new JcaX509v3CertificateBuilder( subject, BigInteger.ONE, Date.from( now.minus( 1, ChronoUnit.DAYS ) ),
                            Date.from( now.plus( 30, ChronoUnit.DAYS ) ), subject, keys.getPublic() )
                            .build( new JcaContentSignerBuilder( "EC".equals( kind ) ? "SHA256withECDSA" : "SHA256withRSA" ).build( keys.getPrivate() ) ) ) );
        } catch( final Exception e ) {
            throw new IllegalStateException( e );
        }
    }

    static Path writeMetadata( final Path directory ) throws Exception {
        return Files.writeString( directory.resolve( "idp-metadata.xml" ), """
                <md:EntityDescriptor xmlns:md="urn:oasis:names:tc:SAML:2.0:metadata" entityID="%1$s">
                  <md:IDPSSODescriptor WantAuthnRequestsSigned="false" protocolSupportEnumeration="urn:oasis:names:tc:SAML:2.0:protocol">
                    <md:KeyDescriptor use="signing"><ds:KeyInfo xmlns:ds="http://www.w3.org/2000/09/xmldsig#"><ds:X509Data>
                      <ds:X509Certificate>%2$s</ds:X509Certificate></ds:X509Data></ds:KeyInfo></md:KeyDescriptor>
                    <md:SingleLogoutService Binding="urn:oasis:names:tc:SAML:2.0:bindings:HTTP-POST" Location="%3$s"/>
                    <md:SingleSignOnService Binding="urn:oasis:names:tc:SAML:2.0:bindings:HTTP-POST" Location="%3$s"/>
                    <md:SingleSignOnService Binding="urn:oasis:names:tc:SAML:2.0:bindings:HTTP-Redirect" Location="%3$s"/>
                  </md:IDPSSODescriptor>
                </md:EntityDescriptor>
                """.formatted( ENTITY, KEY.pem(), SSO_ADDRESS ) );
    }

    /** The wiki's own key, as an administrator makes it with keytool. */
    static Path writeKeystore( final Path directory, final String type ) throws Exception {
        return writeKeystore( directory, type, WIKI );
    }

    static Path writeKeystore( final Path directory, final String type, final Identity wiki ) throws Exception {
        final KeyStore store = KeyStore.getInstance( type );
        store.load( null, null );
        store.setKeyEntry( "wiki", wiki.keys().getPrivate(), PASSWORD.toCharArray(), new X509Certificate[] { wiki.certificate() } );
        final Path file = directory.resolve( "sp-keystore.jks" );
        try( OutputStream out = Files.newOutputStream( file ) ) {
            store.store( out, PASSWORD.toCharArray() );
        }
        return file;
    }

    static String attribute( final String name, final String friendlyName, final String... values ) {
        final StringBuilder xml = new StringBuilder( "<saml:Attribute Name=\"" + name + "\""
                + ( friendlyName == null ? "" : " FriendlyName=\"" + friendlyName + "\"" ) + ">" );
        for( final String value : values ) {
            xml.append( "<saml:AttributeValue>" ).append( value ).append( "</saml:AttributeValue>" );
        }
        return xml.append( "</saml:Attribute>" ).toString();
    }

    private static String attribute( final String name, final Object value ) {
        return value == null ? "" : " " + name + "=\"" + value + "\"";
    }

    private String assertion() {
        return "<saml:Assertion xmlns:saml=\"urn:oasis:names:tc:SAML:2.0:assertion\" Version=\"2.0\"" + attribute( "ID", assertionId )
                + attribute( "IssueInstant", assertionIssued ) + "><saml:Issuer>" + assertionIssuer + "</saml:Issuer><saml:Subject>"
                + ( nameId == null ? "" : "<saml:NameID>" + nameId + "</saml:NameID>" )
                + ( confirmation != null ? confirmation
                        : "<saml:SubjectConfirmation Method=\"urn:oasis:names:tc:SAML:2.0:cm:bearer\"><saml:SubjectConfirmationData"
                                + attribute( "NotOnOrAfter", confirmedUntil ) + attribute( "Recipient", recipient )
                                + attribute( "InResponseTo", inResponseTo ) + "/></saml:SubjectConfirmation>" )
                + "</saml:Subject>"
                + ( conditions != null ? conditions : "<saml:Conditions" + attribute( "NotBefore", notBefore )
                        + attribute( "NotOnOrAfter", notOnOrAfter ) + "><saml:AudienceRestriction><saml:Audience>" + audience
                        + "</saml:Audience></saml:AudienceRestriction></saml:Conditions>" )
                + ( !statesSignIn ? "" : "<saml:AuthnStatement" + attribute( "SessionIndex", sessionIndex ) + attribute( "AuthnInstant", assertionIssued )
                + attribute( "SessionNotOnOrAfter", sessionEnds )
                + "><saml:AuthnContext><saml:AuthnContextClassRef>urn:oasis:names:tc:SAML:2.0:ac:classes:unspecified"
                + "</saml:AuthnContextClassRef></saml:AuthnContext></saml:AuthnStatement>" ) + "<saml:AttributeStatement>" + attributes
                + "</saml:AttributeStatement></saml:Assertion>";
    }

    private Assertion signedAssertion() throws Exception {
        final Assertion assertion = ( Assertion ) read( assertion() );
        if( encryptNameId ) {
            assertion.getSubject().setNameID( null );
            assertion.getSubject().setEncryptedID( encrypter().encrypt( ( NameID ) read(
                    "<saml:NameID xmlns:saml=\"urn:oasis:names:tc:SAML:2.0:assertion\">" + nameId + "</saml:NameID>" ) ) );
        }
        if( signAssertion ) {
            sign( assertion );
        }
        return assertion;
    }

    private void addTo( final Response response ) throws Exception {
        final Assertion assertion = signedAssertion();
        if( encryptAssertion ) {
            response.getEncryptedAssertions().add( encrypter().encrypt( assertion ) );
        } else {
            response.getAssertions().add( assertion );
        }
    }

    /** The {@code SAMLResponse} field the browser posts. */
    String post() {
        try {
            final Response response = ( Response ) read( "<samlp:Response xmlns:samlp=\"urn:oasis:names:tc:SAML:2.0:protocol\""
                    + " xmlns:saml=\"urn:oasis:names:tc:SAML:2.0:assertion\" Version=\"2.0\"" + attribute( "ID", responseId )
                    + attribute( "IssueInstant", issued ) + attribute( "Destination", destination )
                    + attribute( "InResponseTo", inResponseTo ) + "><saml:Issuer>" + responseIssuer + "</saml:Issuer>"
                    + "<samlp:Status><samlp:StatusCode Value=\"" + status + "\"/></samlp:Status></samlp:Response>" );
            if( before != null ) {
                before.addTo( response );
            }
            addTo( response );
            if( after != null ) {
                after.addTo( response );
            }
            if( signResponse ) {
                sign( response );
            } else {
                XMLObjectSupport.marshall( response );
            }
            return encoded( response );
        } catch( final Exception e ) {
            throw new IllegalStateException( e );
        }
    }

    static String encoded( final XMLObject message ) {
        return Base64.getEncoder().encodeToString( net.shibboleth.shared.xml.SerializeSupport.nodeToString( message.getDOM() )
                .getBytes( StandardCharsets.UTF_8 ) );
    }

    static XMLObject read( final String xml ) throws Exception {
        final BasicParserPool pool = new BasicParserPool();
        pool.initialize();
        return XMLObjectSupport.unmarshallFromInputStream( pool, new ByteArrayInputStream( xml.getBytes( StandardCharsets.UTF_8 ) ) );
    }

    void sign( final SignableSAMLObject message ) throws Exception {
        final BasicX509Credential credential = new BasicX509Credential( signer.certificate(), signer.keys().getPrivate() );
        final Signature signature = ( Signature ) XMLObjectProviderRegistrySupport.getBuilderFactory()
                .ensureBuilder( Signature.DEFAULT_ELEMENT_NAME ).buildObject( Signature.DEFAULT_ELEMENT_NAME );
        signature.setSigningCredential( credential );
        signature.setSignatureAlgorithm( SignatureConstants.ALGO_ID_SIGNATURE_RSA_SHA256 );
        signature.setCanonicalizationAlgorithm( SignatureConstants.ALGO_ID_C14N_EXCL_OMIT_COMMENTS );
        message.setSignature( signature );
        XMLObjectSupport.marshall( message );
        Signer.signObject( signature );
    }

    static Encrypter encrypter() {
        final DataEncryptionParameters data = new DataEncryptionParameters();
        data.setAlgorithm( EncryptionConstants.ALGO_ID_BLOCKCIPHER_AES256_GCM );
        final KeyEncryptionParameters key = new KeyEncryptionParameters();
        key.setAlgorithm( EncryptionConstants.ALGO_ID_KEYTRANSPORT_RSAOAEP );
        key.setEncryptionCredential( new BasicX509Credential( WIKI.certificate() ) );
        final Encrypter encrypter = new Encrypter( data, key );
        encrypter.setKeyPlacement( Encrypter.KeyPlacement.INLINE );
        return encrypter;
    }
}
