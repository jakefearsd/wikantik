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
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.OperatorCreationException;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.opensaml.core.xml.XMLObject;
import org.opensaml.saml.common.xml.SAMLConstants;
import org.opensaml.saml.saml2.metadata.EntitiesDescriptor;
import org.opensaml.saml.saml2.metadata.EntityDescriptor;
import org.opensaml.saml.saml2.metadata.Endpoint;
import org.opensaml.saml.saml2.metadata.IDPSSODescriptor;
import org.opensaml.saml.saml2.metadata.KeyDescriptor;
import org.opensaml.security.credential.Credential;
import org.opensaml.security.credential.UsageType;
import org.opensaml.security.x509.X509Credential;
import org.opensaml.xmlsec.config.impl.DefaultSecurityConfigurationBootstrap;
import org.opensaml.xmlsec.keyinfo.KeyInfoCredentialResolver;
import org.opensaml.xmlsec.keyinfo.KeyInfoCriterion;
import org.springframework.security.saml2.core.Saml2X509Credential;

import java.io.InputStream;
import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.stream.Stream;

/**
 * The SAML identity provider as its metadata describes it.
 *
 * @param entityId   its name, the issuer of its messages
 * @param role       where it takes requests, and what it wants of them
 * @param signedWith the keys its signatures may be made with
 */
record SamlIdentityProvider( String entityId, IDPSSODescriptor role, List< Saml2X509Credential > signedWith ) {

    /** Reads metadata; of several entities in one file the first identity provider counts. */
    static SamlIdentityProvider read( final InputStream in ) throws Exception {
        final EntityDescriptor entity = entities( SamlXml.read( in ) ).filter( e -> role( e ) != null ).findFirst()
                .orElseThrow( () -> new IllegalArgumentException( "the metadata has no identity provider in it, or it has expired" ) );
        final IDPSSODescriptor role = role( entity );
        return new SamlIdentityProvider( entity.getEntityID(), role, keys( role ) );
    }

    /** False once the metadata, or the part of it about this provider, has reached the end it names. */
    boolean isInTime() {
        for( XMLObject part = role; part != null; part = part.getParent() ) {
            if( !SamlXml.isInTime( part ) ) {
                return false;
            }
        }
        return true;
    }

    private static Stream< EntityDescriptor > entities( final XMLObject metadata ) {
        if( !SamlXml.isInTime( metadata ) ) {
            return Stream.empty();
        }
        if( metadata instanceof EntityDescriptor entity ) {
            return Stream.of( entity );
        }
        return metadata instanceof EntitiesDescriptor several ? several.getOrderedChildren().stream()
                .filter( java.util.Objects::nonNull ).flatMap( SamlIdentityProvider::entities ) : Stream.empty();
    }

    private static IDPSSODescriptor role( final EntityDescriptor entity ) {
        final IDPSSODescriptor role = entity.getIDPSSODescriptor( SAMLConstants.SAML20P_NS );
        return role != null && SamlXml.isInTime( role ) ? role : null;
    }

    /**
     * The keys that may sign, as OpenSAML reads them: of a chain of certificates the provider's own, not those of the
     * authorities above it, and keys that come without a certificate.
     */
    private static List< Saml2X509Credential > keys( final IDPSSODescriptor role )
            throws ResolverException, GeneralSecurityException, OperatorCreationException {
        final KeyInfoCredentialResolver reader = DefaultSecurityConfigurationBootstrap.buildBasicInlineKeyInfoCredentialResolver();
        final List< Saml2X509Credential > found = new ArrayList<>();
        for( final KeyDescriptor key : role.getKeyDescriptors() ) {
            if( key.getUse() != UsageType.ENCRYPTION && key.getKeyInfo() != null ) {
                for( final Credential one : reader.resolve( new CriteriaSet( new KeyInfoCriterion( key.getKeyInfo() ) ) ) ) {
                    if( one.getPublicKey() != null ) {
                        found.add( Saml2X509Credential.verification( one instanceof X509Credential named ? named.getEntityCertificate()
                                : envelope( one.getPublicKey() ) ) );
                    }
                }
            }
        }
        return found;
    }

    /**
     * Spring takes a key only in a certificate. This one is made for that and signed with a key nobody keeps; the
     * checks of a signature look at nothing in it but the key.
     */
    private static X509Certificate envelope( final PublicKey key ) throws GeneralSecurityException, OperatorCreationException {
        final X500Name name = new X500Name( "CN=key without a certificate" );
        final Date now = new Date();
        return new JcaX509CertificateConverter().getCertificate( new JcaX509v3CertificateBuilder( name, BigInteger.ONE, now, now, name, key )
                .build( new JcaContentSignerBuilder( "SHA256withECDSA" ).build( KeyPairGenerator.getInstance( "EC" ).generateKeyPair().getPrivate() ) ) );
    }

    /** Where it takes requests that come with this binding. */
    String signOnAddress( final String binding ) {
        return address( role.getSingleSignOnServices(), binding );
    }

    /** Where it takes answers to its sign-out requests. */
    String signOutAddress( final String binding ) {
        return address( role.getSingleLogoutServices(), binding );
    }

    private String address( final List< ? extends Endpoint > services, final String binding ) {
        final String address = services.stream().filter( s -> binding.equals( s.getBinding() ) ).map( Endpoint::getLocation ).findFirst()
                .orElseThrow( () -> new IllegalStateException( "The identity provider " + entityId + " does not offer the binding " + binding ) );
        if( !address.matches( "(?i)https?://.*" ) ) {
            throw new IllegalStateException( "The identity provider " + entityId + " names an address that is not one of the web" );
        }
        return address;
    }
}
