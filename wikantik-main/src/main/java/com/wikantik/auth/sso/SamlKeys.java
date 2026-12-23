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

import net.shibboleth.shared.resolver.CriteriaSet;
import net.shibboleth.shared.resolver.ResolverException;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.OperatorCreationException;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.bouncycastle.util.io.pem.PemObject;
import org.bouncycastle.util.io.pem.PemWriter;
import org.opensaml.saml.criterion.RoleDescriptorCriterion;
import org.opensaml.saml.saml2.encryption.Decrypter;
import org.opensaml.saml.saml2.encryption.EncryptedElementTypeEncryptedKeyResolver;
import org.opensaml.saml.saml2.metadata.SPSSODescriptor;
import org.opensaml.saml.security.impl.SAMLMetadataSignatureSigningParametersResolver;
import org.opensaml.security.credential.Credential;
import org.opensaml.security.credential.CredentialSupport;
import org.opensaml.xmlsec.SignatureSigningParameters;
import org.opensaml.xmlsec.config.impl.DefaultSecurityConfigurationBootstrap;
import org.opensaml.xmlsec.criterion.SignatureSigningConfigurationCriterion;
import org.opensaml.xmlsec.encryption.support.ChainingEncryptedKeyResolver;
import org.opensaml.xmlsec.encryption.support.InlineEncryptedKeyResolver;
import org.opensaml.xmlsec.encryption.support.SimpleRetrievalMethodEncryptedKeyResolver;
import org.opensaml.xmlsec.impl.BasicSignatureSigningConfiguration;
import org.opensaml.xmlsec.keyinfo.impl.StaticKeyInfoCredentialResolver;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringWriter;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.Date;
import java.util.List;

/**
 * The key pair the wiki signs with and is sent encrypted assertions for.
 *
 * @param privateKey  the private key
 * @param certificate the certificate the identity provider knows
 */
record SamlKeys( PrivateKey privateKey, X509Certificate certificate ) {

    private static final Logger LOG = LogManager.getLogger( SamlKeys.class );

    private static final String ALIAS = "wikantik-saml";
    private static final String CERTIFICATE_FILE = "saml-signing-cert";
    private static final int LIFE_DAYS = 20 * 365;

    /**
     * The first key in the keystore, JKS or PKCS12. A keystore that does not exist is made, with the certificate beside
     * it as a file, for the administrator to give to the identity provider.
     *
     * @throws IllegalStateException when a password is missing or there is no key to be had
     */
    static SamlKeys load( final String location, final String storePassword, final String keyPassword ) {
        if( isMissing( storePassword ) || isMissing( keyPassword ) ) {
            throw new IllegalStateException( "SAML needs both " + SSOConfig.PROP_SAML_KEYSTORE_PASSWORD + " and "
                    + SSOConfig.PROP_SAML_PRIVATE_KEY_PASSWORD );
        }
        try {
            // The default type of the JDK reads both kinds, whatever the file is called.
            final KeyStore store = KeyStore.getInstance( KeyStore.getDefaultType() );
            try( InputStream in = open( location, storePassword, keyPassword ) ) {
                store.load( in, storePassword.toCharArray() );
            }
            for( final String alias : Collections.list( store.aliases() ) ) {
                if( store.getKey( alias, keyPassword.toCharArray() ) instanceof PrivateKey key
                        && store.getCertificate( alias ) instanceof X509Certificate certificate ) {
                    return new SamlKeys( key, certificate );
                }
            }
            throw new IllegalStateException( "The keystore " + location + " holds no private key with a certificate" );
        } catch( final IOException | GeneralSecurityException | OperatorCreationException e ) {
            throw new IllegalStateException( "The keystore " + location + " cannot be used", e );
        }
    }

    private Credential credential() {
        return CredentialSupport.getSimpleCredential( certificate, privateKey );
    }

    /** Opens what was encrypted for the wiki. */
    Decrypter decrypter() {
        final Decrypter decrypter = new Decrypter( null, new StaticKeyInfoCredentialResolver( credential() ),
                new ChainingEncryptedKeyResolver( List.of( new InlineEncryptedKeyResolver(), new EncryptedElementTypeEncryptedKeyResolver(),
                        new SimpleRetrievalMethodEncryptedKeyResolver() ) ) );
        decrypter.setRootInNewDocument( true );
        return decrypter;
    }

    /**
     * How the wiki signs: with the first algorithm that fits the key among those its own metadata lists, else the first
     * of OpenSAML's.
     *
     * @throws IllegalStateException when there is none
     */
    SignatureSigningParameters signing( final SPSSODescriptor wiki ) {
        final BasicSignatureSigningConfiguration usual = DefaultSecurityConfigurationBootstrap.buildDefaultSignatureSigningConfiguration();
        usual.setSigningCredentials( List.of( credential() ) );
        final SignatureSigningParameters found;
        try {
            found = new SAMLMetadataSignatureSigningParametersResolver().resolveSingle(
                    new CriteriaSet( new SignatureSigningConfigurationCriterion( usual ), new RoleDescriptorCriterion( wiki ) ) );
        } catch( final ResolverException e ) {
            throw new IllegalStateException( "There is no way to sign SAML messages", e );
        }
        if( found == null ) {
            throw new IllegalStateException( "The key in the SAML keystore fits no algorithm to sign with" );
        }
        return found;
    }

    private static boolean isMissing( final String password ) {
        return password == null || password.isBlank();
    }

    private static InputStream open( final String location, final String storePassword, final String keyPassword )
            throws IOException, GeneralSecurityException, OperatorCreationException {
        final URL packaged = SsoFiles.packaged( location );
        if( packaged != null ) {
            return packaged.openStream();
        }
        final Path file = SsoFiles.path( location );
        if( Files.notExists( file ) ) {
            make( file, storePassword, keyPassword );
        }
        return Files.newInputStream( file );
    }

    private static void make( final Path file, final String storePassword, final String keyPassword )
            throws IOException, GeneralSecurityException, OperatorCreationException {
        final KeyPairGenerator generator = KeyPairGenerator.getInstance( "RSA" );
        generator.initialize( 2048 );
        final KeyPair keys = generator.generateKeyPair();
        final X500Name name = new X500Name( "CN=" + InetAddress.getLocalHost().getHostName() );
        final Instant from = Instant.now().minusSeconds( 1 );
        final X509CertificateHolder signed = new JcaX509v3CertificateBuilder( name, BigInteger.ONE, Date.from( from ),
                Date.from( from.plus( LIFE_DAYS, ChronoUnit.DAYS ) ), name, keys.getPublic() )
                .build( new JcaContentSignerBuilder( "SHA256withRSA" ).build( keys.getPrivate() ) );
        final X509Certificate certificate = new JcaX509CertificateConverter().getCertificate( signed );

        final KeyStore store = KeyStore.getInstance( KeyStore.getDefaultType() );
        store.load( null, null );
        store.setKeyEntry( ALIAS, keys.getPrivate(), keyPassword.toCharArray(), new Certificate[] { certificate } );
        final Path directory = file.toAbsolutePath().getParent();
        Files.createDirectories( directory );
        try( OutputStream out = Files.newOutputStream( file ) ) {
            store.store( out, storePassword.toCharArray() );
        }
        Files.write( directory.resolve( CERTIFICATE_FILE + ".crt" ), certificate.getEncoded() );
        writePem( directory.resolve( CERTIFICATE_FILE + ".pem" ), certificate.getEncoded() );
        writePem( directory.resolve( CERTIFICATE_FILE + ".key" ), keys.getPrivate().getEncoded() );
        LOG.info( "Made the SAML keystore {}, with its certificate in {}.crt beside it", file, CERTIFICATE_FILE );
    }

    /** The file's name is also the type in its first line, as in every such file made so far. */
    private static void writePem( final Path file, final byte[] content ) throws IOException {
        final StringWriter text = new StringWriter();
        try( PemWriter pem = new PemWriter( text ) ) {
            pem.writeObject( new PemObject( file.getFileName().toString(), content ) );
        }
        Files.writeString( file, text.toString() );
    }
}
