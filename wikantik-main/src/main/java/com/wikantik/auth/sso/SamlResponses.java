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
import org.opensaml.saml.common.SAMLVersion;
import org.opensaml.saml.saml2.core.Assertion;
import org.opensaml.saml.saml2.core.Attribute;
import org.opensaml.saml.saml2.core.AttributeStatement;
import org.opensaml.saml.saml2.core.Audience;
import org.opensaml.saml.saml2.core.AudienceRestriction;
import org.opensaml.saml.saml2.core.AuthnStatement;
import org.opensaml.saml.saml2.core.Conditions;
import org.opensaml.saml.saml2.core.EncryptedAssertion;
import org.opensaml.saml.saml2.core.Issuer;
import org.opensaml.saml.saml2.core.NameID;
import org.opensaml.saml.saml2.core.NameIDType;
import org.opensaml.saml.saml2.core.Response;
import org.opensaml.saml.saml2.core.StatusCode;
import org.opensaml.saml.saml2.core.Subject;
import org.opensaml.saml.saml2.core.SubjectConfirmation;
import org.opensaml.saml.saml2.core.SubjectConfirmationData;
import org.opensaml.saml.saml2.encryption.Decrypter;
import org.opensaml.saml.saml2.encryption.EncryptedElementTypeEncryptedKeyResolver;
import org.opensaml.security.credential.CredentialSupport;
import org.opensaml.xmlsec.encryption.support.ChainingEncryptedKeyResolver;
import org.opensaml.xmlsec.encryption.support.DecryptionException;
import org.opensaml.xmlsec.encryption.support.InlineEncryptedKeyResolver;
import org.opensaml.xmlsec.encryption.support.SimpleRetrievalMethodEncryptedKeyResolver;
import org.opensaml.xmlsec.keyinfo.impl.StaticKeyInfoCredentialResolver;
import org.springframework.security.saml2.core.Saml2Error;
import org.springframework.security.saml2.core.Saml2ErrorCodes;
import org.springframework.security.saml2.core.Saml2ResponseValidatorResult;
import org.springframework.security.saml2.core.Saml2X509Credential;
import org.springframework.security.saml2.provider.service.authentication.OpenSaml5AuthenticationProvider;
import org.springframework.security.saml2.provider.service.authentication.OpenSaml5AuthenticationProvider.AssertionToken;
import org.springframework.security.saml2.provider.service.authentication.OpenSaml5AuthenticationProvider.ResponseToken;
import org.springframework.security.saml2.provider.service.authentication.Saml2Authentication;
import org.springframework.security.saml2.provider.service.authentication.Saml2AuthenticationException;
import org.springframework.security.saml2.provider.service.authentication.Saml2AuthenticationToken;
import org.springframework.security.saml2.provider.service.registration.RelyingPartyRegistration;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Checks the responses of a SAML identity provider. Spring Security reads them, checks every signature against the
 * provider's published keys and decrypts; the other rules of the web sign-on profile are the wiki's own, because
 * Spring's differ from what providers registered with the wiki rely on: they allow no response to a request of another
 * browser session, one address only, and no name in the subject's confirmation, and they let a response be used twice.
 * <p>
 * The first assertion with a statement about a sign-in counts; the others may say what they like.
 */
final class SamlResponses {

    private static final Logger LOG = LogManager.getLogger( SamlResponses.class );

    /** What may still be replayed: the ids of responses and assertions seen, until they are too old to be accepted anyway. */
    private final Map< String, Instant > seen = new ConcurrentHashMap<>();
    private final OpenSaml5AuthenticationProvider checks;
    private final SamlServiceProvider wiki;
    private final SamlKeys keys;

    SamlResponses( final SamlServiceProvider wiki, final SamlKeys keys ) {
        this.wiki = wiki;
        this.keys = keys;
        this.checks = new OpenSaml5AuthenticationProvider();
        // Last, so that only a response which is good in every other way is remembered as used. It also turns off
        // Spring's demand for a name in the subject itself.
        checks.setValidateResponseAfterAssertions( true );
        checks.setAssertionValidator( token -> judged( Saml2ErrorCodes.INVALID_ASSERTION, () -> check( token ) ) );
        checks.setResponseValidator( token -> judged( Saml2ErrorCodes.INVALID_RESPONSE, () -> check( token ) ) );
        checks.setResponseAuthenticationConverter( token ->
                new Saml2Authentication( assertion( signIn( token.getResponse() ).orElseThrow() ), token.getToken().getSaml2Response(), List.of() ) );
    }

    /**
     * What the provider says about the person.
     *
     * @throws Saml2AuthenticationException when the response cannot be believed
     */
    SsoAssertion check( final Response response, final String xml, final SamlIdentityProvider provider ) {
        final RelyingPartyRegistration both = RelyingPartyRegistration.withRegistrationId( "saml" )
                .entityId( wiki.entityId() )
                .assertionConsumerServiceLocation( wiki.consumer().getLocation() )
                .decryptionX509Credentials( all -> all.add( Saml2X509Credential.decryption( keys.privateKey(), keys.certificate() ) ) )
                .assertingPartyMetadata( idp -> idp.entityId( provider.entityId() )
                        .singleSignOnServiceLocation( provider.role().getSingleSignOnServices().getFirst().getLocation() )
                        .verificationX509Credentials( all -> all.addAll( provider.signedWith() ) ) )
                .build();
        return ( SsoAssertion ) checks.authenticate( new Saml2AuthenticationToken( both, opened( response, xml ) ) ).getPrincipal();
    }

    /**
     * Spring does not decrypt an assertion in a response that is not signed itself. The assertion within may be signed,
     * and then it is as good as one sent openly, so it is taken out of its envelope before Spring sees the response.
     */
    private String opened( final Response response, final String xml ) {
        if( response.isSigned() || response.getEncryptedAssertions().isEmpty() ) {
            return xml;
        }
        final Decrypter decrypter = new Decrypter( null,
                new StaticKeyInfoCredentialResolver( CredentialSupport.getSimpleCredential( keys.certificate(), keys.privateKey() ) ),
                new ChainingEncryptedKeyResolver( List.of( new InlineEncryptedKeyResolver(), new EncryptedElementTypeEncryptedKeyResolver(),
                        new SimpleRetrievalMethodEncryptedKeyResolver() ) ) );
        decrypter.setRootInNewDocument( true );
        try {
            for( final EncryptedAssertion closed : response.getEncryptedAssertions() ) {
                response.getAssertions().add( decrypter.decrypt( closed ) );
            }
        } catch( final DecryptionException e ) {
            throw new IllegalArgumentException( "An assertion cannot be decrypted", e );
        }
        response.getEncryptedAssertions().clear();
        return SamlXml.write( response );
    }

    /** The first assertion that states a sign-in. */
    private static Optional< Assertion > signIn( final Response response ) {
        return response.getAssertions().stream().filter( a -> !a.getAuthnStatements().isEmpty() ).findFirst();
    }

    private static Saml2ResponseValidatorResult judged( final String code, final Runnable rules ) {
        try {
            rules.run();
            return Saml2ResponseValidatorResult.success();
        } catch( final Broken e ) {
            LOG.debug( "A SAML response breaks a rule ({}): {}", code, e.getMessage() );
            return Saml2ResponseValidatorResult.failure( new Saml2Error( code, e.getMessage() ) );
        }
    }

    /** A rule the message breaks. */
    private static final class Broken extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Broken( final String rule ) {
            super( rule );
        }
    }

    private static void require( final boolean kept, final String rule ) {
        if( !kept ) {
            throw new Broken( rule );
        }
    }

    // ---- the response

    private void check( final ResponseToken token ) {
        final Response response = token.getResponse();
        final Assertion assertion = signIn( response ).orElseThrow( () -> new Broken( "The response states no sign-in" ) );
        require( SAMLVersion.VERSION_20.equals( response.getVersion() ), "The response is not SAML 2.0" );
        require( response.getStatus() != null && response.getStatus().getStatusCode() != null
                && StatusCode.SUCCESS.equals( response.getStatus().getStatusCode().getValue() ), "The provider reports no success" );
        require( wiki.consumerAddresses().contains( response.getDestination() ), "The response is for another address" );
        if( response.getIssuer() != null ) {
            requireIssuer( response.getIssuer(), token.getToken() );
        }
        requireRecent( response.getIssueInstant(), "The response" );
        requireNew( response.getID(), response.getIssueInstant() );
        requireNew( assertion.getID(), confirmation( assertion, response.getDestination() ).getSubjectConfirmationData().getNotOnOrAfter() );
    }

    private static void requireIssuer( final Issuer issuer, final Saml2AuthenticationToken token ) {
        final String provider = token.getRelyingPartyRegistration().getAssertingPartyMetadata().getEntityId();
        require( issuer != null && provider.equals( issuer.getValue() )
                && ( issuer.getFormat() == null || NameIDType.ENTITY.equals( issuer.getFormat() ) ), "It was issued by somebody else" );
    }

    private static void requireRecent( final Instant issued, final String what ) {
        require( issued != null && issued.isAfter( Instant.now().minus( SamlXml.CLOCK_SKEW ) )
                && issued.isBefore( Instant.now().plus( SamlXml.CLOCK_SKEW ) ), what + " was issued too long ago, or in the future" );
    }

    /** @param until when it stops being acceptable, clocks aside */
    private void requireNew( final String id, final Instant until ) {
        final Instant now = Instant.now();
        seen.values().removeIf( now::isAfter );
        require( id != null, "It has no id" );
        // Twice the tolerance: a clock that is ahead may have written the time.
        require( seen.putIfAbsent( id, until.plus( SamlXml.CLOCK_SKEW.multipliedBy( 2 ) ) ) == null, "It was used before" );
    }

    // ---- the assertion

    private void check( final AssertionToken token ) {
        final Assertion assertion = token.getAssertion();
        final Response response = ( Response ) Objects.requireNonNull( assertion.getParent(), "the response" );
        if( signIn( response ).filter( first -> first == assertion ).isEmpty() ) {
            return; // not the one that counts
        }
        require( assertion.isSigned() || !wiki.wantsSignedAssertions(), "The assertion itself is not signed" );
        require( SAMLVersion.VERSION_20.equals( assertion.getVersion() ), "The assertion is not SAML 2.0" );
        requireRecent( assertion.getIssueInstant(), "The assertion" );
        requireIssuer( assertion.getIssuer(), token.getToken() );
        final SubjectConfirmation confirmation = confirmation( assertion, response.getDestination() );
        require( name( assertion.getSubject(), confirmation ) != null, "The assertion names nobody" );
        if( assertion.getConditions() != null ) {
            requireMet( assertion.getConditions() );
        }
        for( final AuthnStatement statement : assertion.getAuthnStatements() ) {
            require( statement.getSessionNotOnOrAfter() == null || statement.getSessionNotOnOrAfter().isAfter( Instant.now() ),
                    "The session at the provider is over" );
        }
    }

    private void requireMet( final Conditions conditions ) {
        final Instant now = Instant.now();
        require( conditions.getNotBefore() == null || !conditions.getNotBefore().minus( SamlXml.CLOCK_SKEW ).isAfter( now ), "The assertion is not valid yet" );
        require( conditions.getNotOnOrAfter() == null || !conditions.getNotOnOrAfter().plus( SamlXml.CLOCK_SKEW ).isBefore( now ), "The assertion is no longer valid" );
        require( !conditions.getAudienceRestrictions().isEmpty(), "The assertion names no audience" );
        for( final AudienceRestriction restriction : conditions.getAudienceRestrictions() ) {
            require( restriction.getAudiences().stream().map( Audience::getURI ).anyMatch( wiki.entityId()::equals ), "The assertion is for another audience" );
        }
    }

    /** The first confirmation that whoever brings the assertion to {@code destination}, now, may sign in with it. */
    private static SubjectConfirmation confirmation( final Assertion assertion, final String destination ) {
        final Subject subject = assertion.getSubject();
        require( subject != null, "The assertion has no subject" );
        return subject.getSubjectConfirmations().stream()
                .filter( c -> SubjectConfirmation.METHOD_BEARER.equals( c.getMethod() ) && confirms( c.getSubjectConfirmationData(), destination ) )
                .findFirst().orElseThrow( () -> new Broken( "Nothing confirms that the bearer may sign in here and now" ) );
    }

    private static boolean confirms( final SubjectConfirmationData data, final String destination ) {
        return data != null && data.getNotBefore() == null && data.getNotOnOrAfter() != null
                && !data.getNotOnOrAfter().plus( SamlXml.CLOCK_SKEW ).isBefore( Instant.now() )
                && destination != null && data.getRecipient() != null && sameAddress( data.getRecipient(), destination );
    }

    /** Same address, whether or not a default port is written and however the host is spelt. */
    private static boolean sameAddress( final String one, final String other ) {
        try {
            return normal( one ).equals( normal( other ) );
        } catch( final IllegalArgumentException e ) {
            throw new Broken( "The recipient is not an address: " + e.getMessage() );
        }
    }

    private static List< Object > normal( final String address ) {
        final URI uri = URI.create( address );
        final String scheme = String.valueOf( uri.getScheme() ).toLowerCase( Locale.ROOT );
        final int port = uri.getPort() >= 0 ? uri.getPort() : "https".equals( scheme ) ? 443 : "http".equals( scheme ) ? 80 : -1;
        return List.of( scheme, String.valueOf( uri.getHost() ).toLowerCase( Locale.ROOT ), port, String.valueOf( uri.getRawPath() ),
                String.valueOf( uri.getRawQuery() ) );
    }

    /** The person's name: the subject's, else the one in the confirmation; null when there is none. */
    private static String name( final Subject subject, final SubjectConfirmation confirmation ) {
        final NameID name = subject.getNameID() != null ? subject.getNameID() : confirmation.getNameID();
        return name == null ? null : name.getValue();
    }

    // ---- what it says

    private SsoAssertion assertion( final Assertion checked ) {
        final Map< String, Object > attributes = new HashMap<>();
        for( final AttributeStatement statement : checked.getAttributeStatements() ) {
            for( final Attribute attribute : statement.getAttributes() ) {
                final ArrayList< String > values = new ArrayList<>( attribute.getAttributeValues().stream().map( XMLObject::getDOM )
                        .filter( Objects::nonNull ).map( dom -> dom.getTextContent().trim() ).toList() );
                if( !values.isEmpty() ) {
                    attributes.put( attribute.getName(), values );
                    if( attribute.getFriendlyName() != null && !attribute.getFriendlyName().isBlank() ) {
                        attributes.put( attribute.getFriendlyName(), values );
                    }
                }
            }
        }
        final SubjectConfirmation confirmation = confirmation( checked, ( ( Response ) checked.getParent() ).getDestination() );
        final String name = name( checked.getSubject(), confirmation );
        final String session = checked.getAuthnStatements().getFirst().getSessionIndex();
        return new SsoAssertion( name, SSOLoginModule.firstScalar( attributes.get( "username" ) ), false, null,
                session == null ? name : session, attributes );
    }
}
