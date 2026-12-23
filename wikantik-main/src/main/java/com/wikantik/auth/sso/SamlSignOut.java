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
import org.opensaml.saml.common.SAMLVersion;
import org.opensaml.saml.saml2.core.LogoutRequest;
import org.opensaml.saml.saml2.core.LogoutResponse;
import org.opensaml.saml.saml2.core.NameID;
import org.opensaml.saml.saml2.core.SessionIndex;
import org.opensaml.saml.saml2.core.Status;
import org.opensaml.saml.saml2.core.StatusCode;
import org.opensaml.saml.security.impl.SAMLSignatureProfileValidator;
import org.opensaml.security.SecurityException;
import org.opensaml.security.credential.Credential;
import org.opensaml.security.credential.CredentialSupport;
import org.opensaml.xmlsec.crypto.XMLSigningUtil;
import org.opensaml.xmlsec.encryption.support.DecryptionException;
import org.opensaml.xmlsec.signature.support.SignatureException;
import org.opensaml.xmlsec.signature.support.SignatureValidator;
import org.springframework.security.saml2.core.Saml2X509Credential;
import org.springframework.web.util.HtmlUtils;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;

/**
 * Answers a SAML identity provider that sends the reader's browser here to sign out.
 *
 * @param idp  who may ask for it
 * @param keys what a name is encrypted for
 */
record SamlSignOut( SamlIdentityProvider idp, SamlServiceProvider wiki, SamlKeys keys ) {

    private static final Logger LOG = LogManager.getLogger( SamlSignOut.class );

    /**
     * Answers a sign-out request that comes through the browser. Its signature may be missing, but then it must name the
     * provider's session: that is not to be guessed, while a person's name is.
     *
     * @param redirect   the address the request came in, or null when it was posted
     * @param relayState what the provider wants back with the answer; may be null
     */
    SsoAnswer answer( final LogoutRequest signOut, final SamlRedirect redirect, final String relayState ) {
        if( signOut.getIssuer() != null && !idp.entityId().equals( signOut.getIssuer().getValue() ) ) {
            throw new IllegalArgumentException( "The sign-out request comes from somebody else" );
        }
        final boolean signed = isSigned( signOut, redirect );
        final String name = name( signOut );
        final String session = signOut.getSessionIndexes().stream().map( SessionIndex::getValue ).findFirst().orElse( null );
        if( session == null && !signed ) {
            throw new IllegalArgumentException( "The sign-out request is not signed and names no session" );
        }
        LOG.debug( "Answering a sign-out request of the identity provider" );
        return new SsoAnswer.SignOut( true, session != null ? session : name, form( idp.signOutAddress( SamlXml.POST ),
                Base64.getEncoder().encodeToString( SamlXml.write( logoutResponse( signOut, idp, wiki ) ).getBytes( StandardCharsets.UTF_8 ) ),
                relayState ) );
    }

    /** The person it is about, null when it does not say. */
    private String name( final LogoutRequest signOut ) {
        try {
            final NameID name = signOut.getEncryptedID() == null ? signOut.getNameID() : ( NameID ) keys.decrypter().decrypt( signOut.getEncryptedID() );
            return name == null ? null : name.getValue();
        } catch( final DecryptionException e ) {
            throw new IllegalArgumentException( "The name in the sign-out request cannot be decrypted", e );
        }
    }

    /**
     * A request may be signed in itself, over the address it came in, or both.
     *
     * @throws IllegalArgumentException when a signature is there that is not the provider's
     */
    private boolean isSigned( final LogoutRequest signOut, final SamlRedirect redirect ) {
        final boolean inside = signOut.getSignature() != null;
        final boolean outside = redirect != null && redirect.isSigned();
        if( inside && !madeByProvider( key -> {
            new SAMLSignatureProfileValidator().validate( signOut.getSignature() );
            SignatureValidator.validate( signOut.getSignature(), key );
            return true;
        } ) || outside && !madeByProvider( key -> XMLSigningUtil.verifyWithURI( key, redirect.algorithm(), redirect.signature(), redirect.signedPart() ) ) ) {
            throw new IllegalArgumentException( "The sign-out request is not signed by the identity provider" );
        }
        return inside || outside;
    }

    /** A check of a signature with one key. */
    @FunctionalInterface
    private interface Check {
        boolean passes( Credential key ) throws SignatureException, SecurityException;
    }

    private boolean madeByProvider( final Check check ) {
        for( final Saml2X509Credential known : idp.signedWith() ) {
            try {
                if( check.passes( CredentialSupport.getSimpleCredential( known.getCertificate(), null ) ) ) {
                    return true;
                }
            } catch( final SignatureException | SecurityException e ) {
                LOG.debug( "A key of the identity provider did not make this signature: {}", e.getMessage() );
            }
        }
        return false;
    }

    private static LogoutResponse logoutResponse( final LogoutRequest answered, final SamlIdentityProvider idp, final SamlServiceProvider wiki ) {
        final StatusCode code = SamlXml.make( StatusCode.DEFAULT_ELEMENT_NAME );
        code.setValue( StatusCode.SUCCESS );
        final Status status = SamlXml.make( Status.DEFAULT_ELEMENT_NAME );
        status.setStatusCode( code );
        final LogoutResponse response = SamlXml.make( LogoutResponse.DEFAULT_ELEMENT_NAME );
        response.setID( SamlXml.newId() );
        response.setIssuer( SamlXml.issuer( wiki.entityId() ) );
        response.setIssueInstant( Instant.now() );
        response.setVersion( SAMLVersion.VERSION_20 );
        response.setDestination( idp.signOutAddress( SamlXml.POST ) );
        response.setInResponseTo( answered.getID() );
        response.setStatus( status );
        return response;
    }

    /** A page that sends the answer on to the provider by itself. */
    private static String form( final String address, final String message, final String relayState ) {
        return """
                <!DOCTYPE html>
                <html>
                <body onload="document.forms[0].submit()">
                <noscript><p>Press Continue to finish signing out.</p></noscript>
                <form action="%s" method="post">
                %s<input type="hidden" name="SAMLResponse" value="%s"/>
                <noscript><input type="submit" value="Continue"/></noscript>
                </form>
                </body>
                </html>
                """.formatted( HtmlUtils.htmlEscape( address ),
                relayState == null ? "" : "<input type=\"hidden\" name=\"RelayState\" value=\"" + HtmlUtils.htmlEscape( relayState ) + "\"/>\n",
                HtmlUtils.htmlEscape( message ) );
    }
}
