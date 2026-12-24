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

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.opensaml.core.xml.XMLObject;
import org.opensaml.saml.common.xml.SAMLConstants;
import org.opensaml.saml.ext.saml2alg.DigestMethod;
import org.opensaml.saml.ext.saml2alg.SigningMethod;
import org.opensaml.saml.ext.saml2mdreqinit.RequestInitiator;
import org.opensaml.saml.saml2.core.NameIDType;
import org.opensaml.saml.saml2.metadata.AssertionConsumerService;
import org.opensaml.saml.saml2.metadata.Endpoint;
import org.opensaml.saml.saml2.metadata.EntityDescriptor;
import org.opensaml.saml.saml2.metadata.Extensions;
import org.opensaml.saml.saml2.metadata.KeyDescriptor;
import org.opensaml.saml.saml2.metadata.NameIDFormat;
import org.opensaml.saml.saml2.metadata.SPSSODescriptor;
import org.opensaml.saml.saml2.metadata.SingleLogoutService;
import org.opensaml.security.credential.UsageType;
import org.opensaml.xmlsec.SignatureSigningParameters;
import org.opensaml.xmlsec.keyinfo.KeyInfoSupport;
import org.opensaml.xmlsec.signature.KeyInfo;
import org.opensaml.xmlsec.signature.support.SignatureConstants;

import javax.xml.XMLConstants;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.stream.StreamResult;
import javax.xml.transform.stream.StreamSource;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.CertificateEncodingException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;

/**
 * The wiki as a SAML service provider, described by the metadata document an administrator registers with the identity
 * provider. When {@link SSOConfig#PROP_SAML_SP_METADATA_PATH} names a file, that file decides: the wiki writes it when
 * it does not exist and adds its present callback address when that is not in it, but it takes nothing out. Requests
 * then name the file's first (or default) address, so a wiki that has moved stays registered as it was.
 */
final class SamlServiceProvider {

    private static final Logger LOG = LogManager.getLogger( SamlServiceProvider.class );

    private static final String REQUEST_INITIATOR = "urn:oasis:names:tc:SAML:profiles:SSO:request-init";
    private static final int LIFE_DAYS = 20 * 365;

    private static final List< String > SIGNING_METHODS = List.of(
            SignatureConstants.ALGO_ID_SIGNATURE_RSA_SHA256, SignatureConstants.ALGO_ID_SIGNATURE_RSA_SHA384,
            SignatureConstants.ALGO_ID_SIGNATURE_RSA_SHA512, SignatureConstants.ALGO_ID_SIGNATURE_RSA_SHA1,
            SignatureConstants.ALGO_ID_SIGNATURE_ECDSA_SHA256, SignatureConstants.ALGO_ID_SIGNATURE_ECDSA_SHA384,
            SignatureConstants.ALGO_ID_SIGNATURE_ECDSA_SHA512, SignatureConstants.ALGO_ID_SIGNATURE_ECDSA_SHA1,
            SignatureConstants.ALGO_ID_SIGNATURE_DSA_SHA1, SignatureConstants.ALGO_ID_MAC_HMAC_SHA256,
            SignatureConstants.ALGO_ID_MAC_HMAC_SHA384, SignatureConstants.ALGO_ID_MAC_HMAC_SHA512,
            SignatureConstants.ALGO_ID_MAC_HMAC_SHA1 );
    private static final List< String > DIGEST_METHODS = List.of( SignatureConstants.ALGO_ID_DIGEST_SHA256,
            SignatureConstants.ALGO_ID_DIGEST_SHA384, SignatureConstants.ALGO_ID_DIGEST_SHA1 );
    private static final List< String > SIGN_OUT_BINDINGS = List.of( SAMLConstants.SAML2_POST_BINDING_URI,
            SAMLConstants.SAML2_POST_SIMPLE_SIGN_BINDING_URI, SAMLConstants.SAML2_REDIRECT_BINDING_URI,
            SAMLConstants.SAML2_SOAP11_BINDING_URI );
    private static final List< String > NAME_FORMATS = List.of( NameIDType.TRANSIENT, NameIDType.PERSISTENT, NameIDType.EMAIL,
            NameIDType.UNSPECIFIED );

    private final String entityId;
    private final SPSSODescriptor role;

    private SamlServiceProvider( final String entityId, final SPSSODescriptor role ) {
        this.entityId = entityId;
        this.role = role;
    }

    /**
     * @param callback the wiki's present address for assertions
     * @param file     the metadata file; null for none
     * @throws IllegalStateException when the file cannot be read or written, or does not describe this service provider
     */
    static SamlServiceProvider describe( final String entityId, final String callback, final SamlKeys keys, final Path file ) {
        final EntityDescriptor present = entity( entityId, callback, keys );
        try {
            if( file != null && Files.exists( file ) ) {
                return new SamlServiceProvider( entityId, merged( entityId, file, role( present ) ) );
            }
            if( file != null ) {
                write( present, file );
            }
        } catch( final IOException | TransformerException e ) {
            throw new IllegalStateException( "The service provider metadata " + file + " cannot be read or written", e );
        }
        return new SamlServiceProvider( entityId, role( present ) );
    }

    String entityId() {
        return entityId;
    }

    /** The address a request asks the assertion to be sent to. */
    AssertionConsumerService consumer() {
        final AssertionConsumerService chosen = role.getDefaultAssertionConsumerService();
        if( chosen == null ) {
            throw new IllegalStateException( "The service provider metadata names no assertion consumer service" );
        }
        return chosen;
    }

    /** Every address an assertion may be sent to. */
    List< String > consumerAddresses() {
        return role.getAssertionConsumerServices().stream().map( Endpoint::getLocation ).filter( Objects::nonNull ).toList();
    }

    boolean signsRequests() {
        return Boolean.TRUE.equals( role.isAuthnRequestsSigned() );
    }

    /** How a request is signed with these keys. */
    SignatureSigningParameters signing( final SamlKeys keys ) {
        return keys.signing( role );
    }

    boolean wantsSignedAssertions() {
        return Boolean.TRUE.equals( role.getWantAssertionsSigned() );
    }

    private static SPSSODescriptor role( final EntityDescriptor entity ) {
        return entity.getSPSSODescriptor( SAMLConstants.SAML20P_NS );
    }

    private static SPSSODescriptor merged( final String entityId, final Path file, final SPSSODescriptor present ) throws IOException, TransformerException {
        final XMLObject read;
        try( InputStream in = Files.newInputStream( file ) ) {
            read = SamlXml.read( in );
        } catch( final IOException e ) {
            throw e;
        } catch( final Exception e ) {
            throw new IOException( "not a metadata document", e );
        }
        if( !( read instanceof EntityDescriptor entity ) || !SamlXml.isInTime( entity ) || !entityId.equals( entity.getEntityID() )
                || role( entity ) == null || !SamlXml.isInTime( role( entity ) ) ) {
            throw new IOException( "it does not describe the service provider " + entityId + ", or it has expired" );
        }
        final SPSSODescriptor known = role( entity );
        boolean changed = known.getExtensions() != null
                && addMissing( known.getExtensions().getUnknownXMLObjects( RequestInitiator.DEFAULT_ELEMENT_NAME ), initiators( present ),
                        known.getExtensions().getUnknownXMLObjects() );
        changed |= addMissing( known.getSingleLogoutServices(), present.getSingleLogoutServices(), known.getSingleLogoutServices() );
        for( final AssertionConsumerService service : List.copyOf( present.getAssertionConsumerServices() ) ) {
            service.setIndex( known.getAssertionConsumerServices().size() );
            changed |= addMissing( known.getAssertionConsumerServices(), List.of( service ), known.getAssertionConsumerServices() );
        }
        if( changed ) {
            write( entity, file );
        }
        return known;
    }

    private static List< XMLObject > initiators( final SPSSODescriptor role ) {
        return role.getExtensions().getUnknownXMLObjects( RequestInitiator.DEFAULT_ELEMENT_NAME );
    }

    /** Adds the endpoints whose binding and address are not among the known ones; true when there was one. */
    private static < T extends XMLObject > boolean addMissing( final List< ? extends XMLObject > known, final List< ? extends T > present,
                                                               final List< T > target ) {
        boolean added = false;
        for( final T one : List.copyOf( present ) ) {
            final Endpoint endpoint = ( Endpoint ) one;
            if( known.stream().map( Endpoint.class::cast ).noneMatch( k -> Objects.equals( k.getBinding(), endpoint.getBinding() )
                    && Objects.equals( k.getLocation(), endpoint.getLocation() ) ) ) {
                one.detach();
                target.add( one );
                added = true;
            }
        }
        return added;
    }

    private static void write( final EntityDescriptor entity, final Path file ) throws IOException, TransformerException {
        final Path directory = file.toAbsolutePath().getParent();
        Files.createDirectories( directory );
        final TransformerFactory transformers = TransformerFactory.newInstance();
        transformers.setFeature( XMLConstants.FEATURE_SECURE_PROCESSING, true );
        final Transformer indenting = transformers.newTransformer();
        indenting.setOutputProperty( OutputKeys.INDENT, "yes" );
        indenting.setOutputProperty( "{http://xml.apache.org/xslt}indent-amount", "4" );
        final StringWriter text = new StringWriter();
        indenting.transform( new StreamSource( new StringReader( SamlXml.write( entity ) ) ), new StreamResult( text ) );
        Files.writeString( file, text.toString() );
        LOG.info( "Wrote the SAML service provider metadata to {}", file );
    }

    private static EntityDescriptor entity( final String entityId, final String callback, final SamlKeys keys ) {
        final EntityDescriptor entity = SamlXml.make( EntityDescriptor.DEFAULT_ELEMENT_NAME );
        entity.setEntityID( entityId );
        entity.setID( SamlXml.newId() );
        entity.setValidUntil( Instant.now().plus( LIFE_DAYS, ChronoUnit.DAYS ) );
        final Extensions algorithms = SamlXml.make( Extensions.DEFAULT_ELEMENT_NAME );
        for( final String uri : SIGNING_METHODS ) {
            final SigningMethod method = SamlXml.make( SigningMethod.DEFAULT_ELEMENT_NAME );
            method.setAlgorithm( uri );
            algorithms.getUnknownXMLObjects().add( method );
        }
        for( final String uri : DIGEST_METHODS ) {
            final DigestMethod method = SamlXml.make( DigestMethod.DEFAULT_ELEMENT_NAME );
            method.setAlgorithm( uri );
            algorithms.getUnknownXMLObjects().add( method );
        }
        entity.setExtensions( algorithms );
        entity.getRoleDescriptors().add( newRole( callback, keys ) );
        return entity;
    }

    private static SPSSODescriptor newRole( final String callback, final SamlKeys keys ) {
        final SPSSODescriptor role = SamlXml.make( SPSSODescriptor.DEFAULT_ELEMENT_NAME );
        role.setAuthnRequestsSigned( false );
        role.setWantAssertionsSigned( false );
        role.addSupportedProtocol( SAMLConstants.SAML20P_NS );
        final Extensions extensions = SamlXml.make( Extensions.DEFAULT_ELEMENT_NAME );
        extensions.getUnknownXMLObjects().add( endpoint( SamlXml.make( RequestInitiator.DEFAULT_ELEMENT_NAME ), REQUEST_INITIATOR, callback ) );
        role.setExtensions( extensions );
        role.getKeyDescriptors().add( key( UsageType.SIGNING, keys ) );
        role.getKeyDescriptors().add( key( UsageType.ENCRYPTION, keys ) );
        for( final String binding : SIGN_OUT_BINDINGS ) {
            role.getSingleLogoutServices().add( endpoint( SamlXml.make( SingleLogoutService.DEFAULT_ELEMENT_NAME ), binding, callback ) );
        }
        for( final String uri : NAME_FORMATS ) {
            final NameIDFormat format = SamlXml.make( NameIDFormat.DEFAULT_ELEMENT_NAME );
            format.setURI( uri );
            role.getNameIDFormats().add( format );
        }
        final AssertionConsumerService consumer = endpoint( SamlXml.make( AssertionConsumerService.DEFAULT_ELEMENT_NAME ),
                SAMLConstants.SAML2_POST_BINDING_URI, callback );
        consumer.setIndex( 0 );
        role.getAssertionConsumerServices().add( consumer );
        return role;
    }

    private static < T extends Endpoint > T endpoint( final T made, final String binding, final String location ) {
        made.setBinding( binding );
        made.setLocation( location );
        return made;
    }

    private static KeyDescriptor key( final UsageType use, final SamlKeys keys ) {
        final KeyInfo info = SamlXml.make( KeyInfo.DEFAULT_ELEMENT_NAME );
        try {
            KeyInfoSupport.addCertificate( info, keys.certificate() );
        } catch( final CertificateEncodingException e ) {
            throw new IllegalStateException( "The SAML certificate cannot be written", e );
        }
        final KeyDescriptor key = SamlXml.make( KeyDescriptor.DEFAULT_ELEMENT_NAME );
        key.setUse( use );
        key.setKeyInfo( info );
        return key;
    }
}
