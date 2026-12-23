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

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletResponse;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.function.Consumer;

import static com.wikantik.auth.sso.SsoTestBrowser.CONTEXT;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Sign-ins through a SAML identity provider: the request the wiki sends, the responses it accepts and refuses, and the
 * service provider metadata it writes. Written against pac4j before it was replaced; apart from {@link StoredAssertion}
 * nothing here knows the implementation.
 */
class SamlSignInConversationTest {

    private static final String CALLBACK = "https://wiki.example" + CONTEXT + "/sso/callback";
    private static final String FAILED = CONTEXT + "/login?error=sso_callback_failed";
    private static final String NOT_STARTED = CONTEXT + "/login?error=sso_redirect_failed";
    private static final String FRONT_PAGE = CONTEXT + "/wiki/Main";
    private static final String REDIRECT = "urn:oasis:names:tc:SAML:2.0:bindings:HTTP-Redirect";
    private static final String POST = "urn:oasis:names:tc:SAML:2.0:bindings:HTTP-POST";

    private final Properties settings = new Properties();
    private final Map< String, String > loginOptions = new HashMap<>();
    private SsoTestBrowser browser;

    @TempDir
    private Path files;

    @BeforeEach
    void setUp() throws Exception {
        settings.setProperty( SSOConfig.PROP_SSO_ENABLED, "true" );
        settings.setProperty( SSOConfig.PROP_SSO_TYPE, "saml" );
        settings.setProperty( SSOConfig.PROP_SAML_IDP_METADATA, SamlTestIdp.writeMetadata( files ).toString() );
        settings.setProperty( SSOConfig.PROP_SAML_SP_ENTITY_ID, "wikantik-sp" );
        settings.setProperty( SSOConfig.PROP_SAML_KEYSTORE_PATH, SamlTestIdp.writeKeystore( files, "JKS" ).toString() );
        settings.setProperty( SSOConfig.PROP_SAML_KEYSTORE_PASSWORD, SamlTestIdp.PASSWORD );
        settings.setProperty( SSOConfig.PROP_SAML_PRIVATE_KEY_PASSWORD, SamlTestIdp.PASSWORD );
        settings.setProperty( SSOConfig.PROP_SAML_AUTHN_REQUEST_BINDING, REDIRECT );
    }

    @AfterEach
    void tearDown() {
        if( browser != null ) {
            browser.close();
        }
    }

    private SsoTestBrowser browser() {
        if( browser == null ) {
            browser = new SsoTestBrowser( new SSOConfig( settings, CALLBACK ), loginOptions );
        }
        return browser;
    }

    private static SamlTestIdp idp() {
        return new SamlTestIdp( CALLBACK );
    }

    private MockHttpServletResponse postAfresh( final SamlTestIdp idp ) {
        browser().session = null;
        return post( idp );
    }

    private MockHttpServletResponse post( final SamlTestIdp idp ) {
        return browser().callback( "POST", Map.of( "SAMLResponse", idp.post() ) );
    }

    private void assertSignedIn( final MockHttpServletResponse response ) {
        assertEquals( FRONT_PAGE, response.getHeader( "Location" ) );
        assertEquals( 303, response.getStatus() );
        assertEquals( Set.of( "Location" ), Set.copyOf( response.getHeaderNames() ) );
        assertEquals( "alice", browser.signedInAs );
    }

    private void assertRefused( final MockHttpServletResponse response ) {
        assertEquals( FAILED, response.getHeader( "Location" ) );
        assertEquals( 302, response.getStatus() );
        assertNull( browser.signedInAs );
        assertNull( StoredAssertion.in( browser.session ) );
    }

    private static Element xml( final byte[] text ) throws Exception {
        final DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware( true );
        final Document document = factory.newDocumentBuilder().parse( new ByteArrayInputStream( text ) );
        return document.getDocumentElement();
    }

    /** Local name and attributes of an element and everything in it, without namespaces, ids, times and key material. */
    private static List< String > outline( final Element element, final String indent ) {
        final List< String > lines = new ArrayList<>();
        final StringBuilder line = new StringBuilder( indent + element.getLocalName() );
        for( int i = 0; i < element.getAttributes().getLength(); i++ ) {
            final Node attribute = element.getAttributes().item( i );
            if( !attribute.getNodeName().startsWith( "xmlns" ) && !Set.of( "ID", "IssueInstant", "validUntil" ).contains( attribute.getNodeName() ) ) {
                line.append( ' ' ).append( attribute.getNodeName() ).append( '=' ).append( attribute.getNodeValue() );
            }
        }
        final List< Element > children = new ArrayList<>();
        for( Node child = element.getFirstChild(); child != null; child = child.getNextSibling() ) {
            if( child instanceof Element e ) {
                children.add( e );
            }
        }
        if( children.isEmpty() && !element.getTextContent().isBlank() && !"X509Certificate".equals( element.getLocalName() ) ) {
            line.append( ": " ).append( element.getTextContent().trim() );
        }
        lines.add( line.toString() );
        children.forEach( c -> lines.addAll( outline( c, indent + " " ) ) );
        return lines;
    }

    // ---- the way to the identity provider

    @Test
    void theAuthnRequestCarriesExactlyThis() throws Exception {
        final MockHttpServletResponse response = browser().login( Map.of() );
        final String address = response.getRedirectedUrl();
        assertEquals( 302, response.getStatus() );
        assertEquals( 3, response.getHeaderNames().size(), response.getHeaderNames().toString() );
        assertEquals( "no-cache, no-store", response.getHeader( "Cache-Control" ) );
        assertEquals( "no-cache", response.getHeader( "Pragma" ) );
        assertEquals( SamlTestIdp.SSO_ADDRESS, address.substring( 0, address.indexOf( '?' ) ) );
        final Map< String, String > sent = SsoTestBrowser.query( address );
        assertEquals( Set.of( "SAMLRequest", "RelayState" ), sent.keySet(), "not signed" );
        assertEquals( CALLBACK, sent.get( "RelayState" ) );

        final Element request = xml( SsoRegisteredAddressTest.request( sent ).getBytes( StandardCharsets.UTF_8 ) );
        assertEquals( List.of( "AuthnRequest AssertionConsumerServiceURL=" + CALLBACK + " Destination=" + SamlTestIdp.SSO_ADDRESS
                + " ForceAuthn=false IsPassive=false ProtocolBinding=" + POST + " ProviderName=pac4j-saml Version=2.0",
                " Issuer Format=urn:oasis:names:tc:SAML:2.0:nameid-format:entity: wikantik-sp" ), outline( request, "" ) );
        assertTrue( Duration.between( Instant.parse( request.getAttribute( "IssueInstant" ) ), Instant.now() ).abs().toSeconds() < 30 );
        assertTrue( request.getAttribute( "ID" ).matches( "_[A-Za-z0-9_-]{30,}" ), request.getAttribute( "ID" ) );
    }

    private void changeProviderMetadata( final String from, final String to ) throws Exception {
        final Path metadata = Path.of( settings.getProperty( SSOConfig.PROP_SAML_IDP_METADATA ) );
        final String text = Files.readString( metadata );
        assertTrue( text.contains( from ), text );
        Files.writeString( metadata, text.replace( from, to ) );
    }

    /** As the Redirect binding has it: a signature over the parameters, not one in the XML. */
    private static void assertSignedByTheWiki( final String address ) throws Exception {
        final Map< String, String > sent = SsoTestBrowser.query( address );
        assertEquals( List.of( "SAMLRequest", "RelayState", "SigAlg", "Signature" ), List.copyOf( sent.keySet() ) );
        assertEquals( "http://www.w3.org/2001/04/xmldsig-more#rsa-sha256", sent.get( "SigAlg" ) );
        final java.security.Signature check = java.security.Signature.getInstance( "SHA256withRSA" );
        check.initVerify( SamlTestIdp.WIKI.certificate() );
        check.update( address.substring( address.indexOf( '?' ) + 1, address.indexOf( "&Signature=" ) ).getBytes( StandardCharsets.UTF_8 ) );
        assertTrue( check.verify( java.util.Base64.getDecoder().decode( sent.get( "Signature" ) ) ) );
        assertFalse( SsoRegisteredAddressTest.request( sent ).contains( "SignatureValue" ) );
    }

    /** Keycloak says so in every realm's metadata. */
    @Test
    void aProviderThatWantsSignedRequestsGetsThem() throws Exception {
        changeProviderMetadata( "WantAuthnRequestsSigned=\"false\"", "WantAuthnRequestsSigned=\"true\"" );
        assertSignedByTheWiki( browser().login( Map.of() ).getRedirectedUrl() );
    }

    @Test
    void theServiceProviderMetadataFileMayAskForSignatures() throws Exception {
        final Path file = files.resolve( "sp-metadata.xml" );
        settings.setProperty( SSOConfig.PROP_SAML_SP_METADATA_PATH, file.toString() );
        browser().login( Map.of() );
        Files.writeString( file, Files.readString( file ).replace( "AuthnRequestsSigned=\"false\"", "AuthnRequestsSigned=\"true\"" )
                .replace( "WantAssertionsSigned=\"false\"", "WantAssertionsSigned=\"true\"" ) );
        browser.close();
        browser = null;
        assertSignedByTheWiki( browser().login( Map.of() ).getRedirectedUrl() );
        bent( i -> { i.signAssertion = false; i.signResponse = true; }, false );
        bent( i -> { }, true );
    }

    @Test
    void aProviderAmongOthersInOneFileIsTheFirstOne() throws Exception {
        final String other = Files.readString( Path.of( settings.getProperty( SSOConfig.PROP_SAML_IDP_METADATA ) ) )
                .replace( SamlTestIdp.ENTITY, "https://second.example" );
        changeProviderMetadata( "</md:EntityDescriptor>", "</md:EntityDescriptor>" + other + "</md:EntitiesDescriptor>" );
        changeProviderMetadata( "<md:EntityDescriptor xmlns:md=\"urn:oasis:names:tc:SAML:2.0:metadata\" entityID=\"" + SamlTestIdp.ENTITY,
                "<md:EntitiesDescriptor xmlns:md=\"urn:oasis:names:tc:SAML:2.0:metadata\"><md:EntityDescriptor entityID=\"" + SamlTestIdp.ENTITY );
        assertTrue( browser().login( Map.of() ).getRedirectedUrl().startsWith( SamlTestIdp.SSO_ADDRESS + "?" ) );
        bent( i -> { }, true );
    }

    @Test
    void aKeyWithoutAStatedUseSigns() throws Exception {
        changeProviderMetadata( " use=\"signing\"", "" );
        bent( i -> { }, true );
    }

    @Test
    void providerMetadataThatHasExpiredIsNotUsed() throws Exception {
        changeProviderMetadata( " entityID=", " validUntil=\"" + Instant.now().minusSeconds( 5 ) + "\" entityID=" );
        assertEquals( NOT_STARTED, browser().login( Map.of() ).getRedirectedUrl() );
        bent( i -> { }, false );
    }

    /** The answer to a POST binding would be a form that posts itself, which the content security policy forbids. */
    @ParameterizedTest
    @ValueSource( strings = { "", POST } )
    void thePostBindingIsNotSupported( final String binding ) throws Exception {
        settings.setProperty( SSOConfig.PROP_SAML_AUTHN_REQUEST_BINDING, binding );
        final MockHttpServletResponse response = browser().login( Map.of() );
        assertEquals( 200, response.getStatus() );
        assertNull( response.getRedirectedUrl() );
        assertEquals( "", response.getContentAsString() );
    }

    @Test
    void aBindingTheProviderDoesNotOfferStartsNothing() {
        settings.setProperty( SSOConfig.PROP_SAML_AUTHN_REQUEST_BINDING, "urn:oasis:names:tc:SAML:2.0:bindings:PAOS" );
        assertEquals( NOT_STARTED, browser().login( Map.of() ).getRedirectedUrl() );
    }

    /** The browser is sent there, so it must not be a script. */
    @Test
    void aProviderAddressThatIsNotOneOfTheWebStartsNothing() throws Exception {
        changeProviderMetadata( SamlTestIdp.SSO_ADDRESS, "javascript:alert(1)//" );
        assertEquals( NOT_STARTED, browser().login( Map.of() ).getRedirectedUrl() );
    }

    @Test
    void theAccountChooserIsNotForSaml() {
        final String address = browser().login( Map.of( "prompt", "select_account" ) ).getRedirectedUrl();
        assertFalse( address.contains( "prompt" ), address );
    }

    @ParameterizedTest
    @ValueSource( strings = { SSOConfig.PROP_SAML_KEYSTORE_PASSWORD, SSOConfig.PROP_SAML_PRIVATE_KEY_PASSWORD } )
    void aMissingKeySettingIsFoundAtTheFirstSignIn( final String setting ) {
        settings.remove( setting );
        assertEquals( NOT_STARTED, browser().login( Map.of() ).getRedirectedUrl() );
    }

    /** A keystore that is no keystore, or that knows certificates but no key of its own. It is left as it is. */
    @ParameterizedTest
    @ValueSource( booleans = { true, false } )
    void aKeystoreWithoutAKeyStartsNothing( final boolean readable ) throws Exception {
        final Path keystore = Path.of( settings.getProperty( SSOConfig.PROP_SAML_KEYSTORE_PATH ) );
        if( readable ) {
            final var store = java.security.KeyStore.getInstance( "JKS" );
            store.load( null, null );
            store.setCertificateEntry( "wiki", SamlTestIdp.WIKI.certificate() );
            try( var out = Files.newOutputStream( keystore ) ) {
                store.store( out, SamlTestIdp.PASSWORD.toCharArray() );
            }
        } else {
            Files.writeString( keystore, "not a keystore" );
        }
        final byte[] before = Files.readAllBytes( keystore );
        assertEquals( NOT_STARTED, browser().login( Map.of() ).getRedirectedUrl() );
        bent( i -> { }, false );
        assertArrayEquals( before, Files.readAllBytes( keystore ) );
    }

    @Test
    void withoutAKeystorePathThereIsNoClient() {
        settings.remove( SSOConfig.PROP_SAML_KEYSTORE_PATH );
        assertEquals( CONTEXT + "/login?error=no_sso_client", browser().login( Map.of() ).getRedirectedUrl() );
    }

    /** An identity provider that was not ready is asked again at a later sign-in. */
    @Test
    void metadataThatAppearsLaterIsRead() throws Exception {
        final Path metadata = Path.of( settings.getProperty( SSOConfig.PROP_SAML_IDP_METADATA ) );
        final String text = Files.readString( metadata );
        Files.delete( metadata );
        assertEquals( NOT_STARTED, browser().login( Map.of() ).getRedirectedUrl() );
        Files.writeString( metadata, text );
        String address = null;
        for( int i = 0; i < 50 && ( address == null || !address.startsWith( SamlTestIdp.SSO_ADDRESS ) ); i++ ) {
            Thread.sleep( 200 );
            address = browser().login( Map.of() ).getRedirectedUrl();
        }
        assertTrue( address.startsWith( SamlTestIdp.SSO_ADDRESS + "?" ), address );
    }

    // ---- the way back

    @Test
    void aSignInEndsOnTheFrontPageInANewSession() {
        browser().login( Map.of() );
        browser.session = ( org.springframework.mock.web.MockHttpSession ) browser.request( "GET", "/", Map.of() ).getSession();
        browser.session.setAttribute( "kept", "value" );
        final var before = browser.session;

        assertSignedIn( post( idp() ) );

        assertTrue( before.isInvalid(), "session fixation" );
        assertNotEquals( before.getId(), browser.session.getId() );
        assertEquals( "value", browser.session.getAttribute( "kept" ) );
        final StoredAssertion stored = StoredAssertion.in( browser.session );
        assertEquals( "alice-name-id", stored.id() );
        assertNull( stored.idToken() );
        assertNull( browser.session.getAttribute( SsoSignOut.ID_TOKEN ) );
    }

    @Test
    void attributesAreFoundByBothTheirNames() {
        assertSignedIn( post( idp() ) );
        final StoredAssertion stored = StoredAssertion.in( browser.session );
        assertEquals( "alice", stored.username() );
        assertEquals( "alice", SSOLoginModule.firstScalar( stored.attributes().get( "username" ) ) );
        assertEquals( "alice@example.com", SSOLoginModule.firstScalar( stored.attributes().get( "email" ) ) );
        assertEquals( "alice@example.com", SSOLoginModule.firstScalar( stored.attributes().get( "urn:oid:0.9.2342.19200300.100.1.3" ) ) );
        assertEquals( List.of( "one", "two" ), stored.attributes().get( "groups" ), "without the spaces around a value" );
    }

    @Test
    void aConfiguredAttributeNamesTheLogin() {
        loginOptions.put( SSOLoginModule.OPTION_CLAIM_LOGIN_NAME, "email" );
        post( idp() );
        assertEquals( "alice@example.com", browser.signedInAs );
    }

    @Test
    void withoutAUserNameTheNameIdSignsIn() {
        final SamlTestIdp idp = idp();
        idp.attributes = SamlTestIdp.attribute( "email", null, "alice@example.com" );
        assertEquals( FRONT_PAGE, post( idp ).getHeader( "Location" ) );
        assertEquals( "alice-name-id", browser.signedInAs );
    }

    /** A response no request asked for, as from a provider's own list of applications, and one that names a request. */
    @ParameterizedTest
    @ValueSource( booleans = { true, false } )
    void anUnsolicitedResponseIsAccepted( final boolean namesARequest ) {
        final SamlTestIdp idp = idp();
        idp.inResponseTo = namesARequest ? "never-sent" : null;
        assertSignedIn( post( idp ) );
    }

    @ParameterizedTest
    @CsvSource( { "JKS", "PKCS12" } )
    void eitherKindOfKeystoreIsRead( final String type ) throws Exception {
        SamlTestIdp.writeKeystore( files, type );
        assertSignedIn( post( idp() ) );
    }

    @Test
    void aMissingKeystoreIsMade() throws Exception {
        final Path directory = files.resolve( "new/keys" );
        settings.setProperty( SSOConfig.PROP_SAML_KEYSTORE_PATH, directory.resolve( "sp.jks" ).toString() );
        assertTrue( browser().login( Map.of() ).getRedirectedUrl().startsWith( SamlTestIdp.SSO_ADDRESS + "?" ) );
        final KeyStore store = KeyStore.getInstance( directory.resolve( "sp.jks" ).toFile(), SamlTestIdp.PASSWORD.toCharArray() );
        final String alias = store.aliases().nextElement();
        final X509Certificate made = ( X509Certificate ) store.getCertificate( alias );
        assertTrue( store.entryInstanceOf( alias, KeyStore.PrivateKeyEntry.class ) );
        assertTrue( made.getSubjectX500Principal().getName().startsWith( "CN=" ) );
        assertEquals( made.getSubjectX500Principal(), made.getIssuerX500Principal() );
        assertEquals( "SHA256WITHRSA", made.getSigAlgName().toUpperCase( java.util.Locale.ROOT ) );
        assertEquals( 2048, ( ( java.security.interfaces.RSAPublicKey ) made.getPublicKey() ).getModulus().bitLength() );
        made.verify( made.getPublicKey() );
        made.checkValidity();
        final long days = Duration.between( Instant.now(), made.getNotAfter().toInstant() ).toDays();
        assertTrue( days > 7_290 && days < 7_310, days + " days" );
        try( var listed = Files.list( directory ) ) { // the certificate as a file, to register it with the provider
            assertEquals( List.of( "saml-signing-cert.crt", "saml-signing-cert.key", "saml-signing-cert.pem", "sp.jks" ),
                    listed.map( p -> p.getFileName().toString() ).sorted().toList() );
        }
        assertEquals( made, java.security.cert.CertificateFactory.getInstance( "X.509" ).generateCertificate(
                Files.newInputStream( directory.resolve( "saml-signing-cert.crt" ) ) ) );

        // the next start uses the same key
        browser.close();
        browser = null;
        browser().login( Map.of() );
        assertEquals( made, KeyStore.getInstance( directory.resolve( "sp.jks" ).toFile(), SamlTestIdp.PASSWORD.toCharArray() ).getCertificate( alias ) );
    }

    @Test
    void theNameMayBeInTheConfirmation() {
        final SamlTestIdp idp = idp();
        idp.nameId = null;
        idp.confirmation = "<saml:SubjectConfirmation Method=\"urn:oasis:names:tc:SAML:2.0:cm:bearer\"><saml:NameID>confirmed-id</saml:NameID>"
                + "<saml:SubjectConfirmationData NotOnOrAfter=\"" + Instant.now().plusSeconds( 60 ) + "\" Recipient=\"" + CALLBACK
                + "\"/></saml:SubjectConfirmation>";
        assertSignedIn( post( idp ) );
        assertEquals( "confirmed-id", StoredAssertion.in( browser.session ).id() );
        bent( i -> i.nameId = null, false );
    }

    // ---- what is refused

    private void bent( final Consumer< SamlTestIdp > change, final boolean accepted ) {
        final SamlTestIdp idp = idp();
        change.accept( idp );
        final MockHttpServletResponse response = postAfresh( idp );
        if( accepted ) {
            assertSignedIn( response );
        } else {
            assertRefused( response );
        }
    }

    @Test
    void theResponseOrTheAssertionMustBeSignedByTheProvider() {
        bent( i -> { i.signAssertion = false; i.signResponse = true; }, true );
        bent( i -> i.signResponse = true, true );
        bent( i -> i.signAssertion = false, false );
        bent( i -> i.signer = SamlTestIdp.STRANGER, false );
        bent( i -> { i.signAssertion = false; i.signResponse = true; i.signer = SamlTestIdp.STRANGER; }, false );
    }

    @Test
    void aChangedAssertionIsRefused() {
        final String changed = new String( java.util.Base64.getDecoder().decode( idp().post() ), StandardCharsets.UTF_8 )
                .replace( ">alice<", ">mallory<" );
        assertRefused( browser().callback( "POST", Map.of( "SAMLResponse",
                java.util.Base64.getEncoder().encodeToString( changed.getBytes( StandardCharsets.UTF_8 ) ) ) ) );
    }

    @Test
    void onlyThisProviderForThisWikiAtThisAddress() {
        bent( i -> i.responseIssuer = "https://another.example", false );
        bent( i -> i.assertionIssuer = "https://another.example", false );
        bent( i -> i.audience = "another-sp", false );
        bent( i -> i.destination = "https://another.example/sso/callback", false );
        bent( i -> i.destination = null, false );
        bent( i -> i.recipient = "https://another.example/sso/callback", false );
        bent( i -> i.recipient = null, false );
        bent( i -> i.recipient = "not an address", false );
    }

    /** The destination is compared as text, the recipient as an address. */
    @Test
    void theDefaultPortDoesNotMakeAnotherRecipient() {
        final String withPort = CALLBACK.replace( "https://wiki.example", "https://WIKI.example:443" );
        bent( i -> i.destination = withPort, false );
        bent( i -> i.recipient = withPort, true );
    }

    @ParameterizedTest
    @ValueSource( strings = { "Requester", "Responder", "AuthnFailed" } )
    void aRefusalOfTheProviderIsRefused( final String status ) {
        bent( i -> i.status = "urn:oasis:names:tc:SAML:2.0:status:" + status, false );
    }

    @Test
    void clocksMayDifferByFiveMinutes() {
        final Instant now = Instant.now();
        bent( i -> i.issued = now.minusSeconds( 270 ), true );
        bent( i -> i.issued = now.minusSeconds( 330 ), false );
        bent( i -> i.issued = now.plusSeconds( 270 ), true );
        bent( i -> i.issued = now.plusSeconds( 330 ), false );
        bent( i -> i.assertionIssued = now.minusSeconds( 270 ), true );
        bent( i -> i.assertionIssued = now.minusSeconds( 330 ), false );
        bent( i -> i.assertionIssued = now.plusSeconds( 330 ), false );
        bent( i -> i.notBefore = now.plusSeconds( 270 ), true );
        bent( i -> i.notBefore = now.plusSeconds( 330 ), false );
        bent( i -> i.notOnOrAfter = now.minusSeconds( 270 ), true );
        bent( i -> i.notOnOrAfter = now.minusSeconds( 330 ), false );
        bent( i -> i.confirmedUntil = now.minusSeconds( 270 ), true );
        bent( i -> i.confirmedUntil = now.minusSeconds( 330 ), false );
    }

    /** Without tolerance, unlike the others. */
    @Test
    void aSessionThatIsOverAtTheProviderIsRefused() {
        bent( i -> i.sessionEnds = Instant.now().minusSeconds( 5 ), false );
        bent( i -> i.sessionEnds = null, true );
    }

    @Test
    void anAssertionIsGoodOnce() {
        final SamlTestIdp idp = idp();
        assertSignedIn( postAfresh( idp ) );
        assertRefused( postAfresh( idp ) );
        // the same assertion in another envelope
        idp.responseId = SamlTestIdp.id();
        assertRefused( postAfresh( idp ) );
        // another assertion in the same envelope
        final SamlTestIdp other = idp();
        assertSignedIn( postAfresh( other ) );
        other.assertionId = SamlTestIdp.id();
        assertRefused( postAfresh( other ) );
    }

    @Test
    void onlyABearerConfirmationCounts() {
        bent( i -> i.confirmation = "", false );
        bent( i -> i.confirmation = "<saml:SubjectConfirmation Method=\"urn:oasis:names:tc:SAML:2.0:cm:bearer\"/>", false );
        bent( i -> i.confirmation = "<saml:SubjectConfirmation Method=\"urn:oasis:names:tc:SAML:2.0:cm:sender-vouches\">"
                + "<saml:SubjectConfirmationData NotOnOrAfter=\"" + Instant.now().plusSeconds( 60 ) + "\" Recipient=\"" + CALLBACK
                + "\"/></saml:SubjectConfirmation>", false );
        bent( i -> i.confirmation = "<saml:SubjectConfirmation Method=\"urn:oasis:names:tc:SAML:2.0:cm:bearer\">"
                + "<saml:SubjectConfirmationData Recipient=\"" + CALLBACK + "\"/></saml:SubjectConfirmation>", false );
        bent( i -> i.confirmation = "<saml:SubjectConfirmation Method=\"urn:oasis:names:tc:SAML:2.0:cm:bearer\">"
                + "<saml:SubjectConfirmationData NotBefore=\"" + Instant.now().minusSeconds( 60 ) + "\" NotOnOrAfter=\""
                + Instant.now().plusSeconds( 60 ) + "\" Recipient=\"" + CALLBACK + "\"/></saml:SubjectConfirmation>", false );
    }

    /** The first assertion about a sign-in counts. */
    @Test
    void ofSeveralAssertionsTheFirstAboutASignInCounts() {
        final SamlTestIdp other = idp();
        other.nameId = "other";
        other.statesSignIn = false;
        bent( i -> i.before = other, true );
        assertEquals( "alice-name-id", StoredAssertion.in( browser.session ).id() );
        bent( i -> i.after = second( idp(), "second" ), true );
        assertEquals( "alice-name-id", StoredAssertion.in( browser.session ).id() );
        bent( i -> i.before = second( idp(), "second" ), true );
        assertEquals( "second", StoredAssertion.in( browser.session ).id() );
        bent( i -> {
            i.before = second( idp(), "second" );
            i.before.audience = "another-sp";
        }, false );
        bent( i -> i.statesSignIn = false, false );
    }

    private static SamlTestIdp second( final SamlTestIdp idp, final String name ) {
        idp.nameId = name;
        return idp;
    }

    @Test
    void withoutConditionsNothingLimitsTheAssertion() {
        bent( i -> i.conditions = "", true );
    }

    @Test
    void conditionsMustNameAnAudience() {
        bent( i -> i.conditions = "<saml:Conditions/>", false );
    }

    @Test
    void encryptedAssertionsAndNamesAreRead() {
        bent( i -> i.encryptAssertion = true, true );
        assertEquals( "alice-name-id", StoredAssertion.in( browser.session ).id() );
        bent( i -> i.encryptNameId = true, true );
        assertEquals( "alice-name-id", StoredAssertion.in( browser.session ).id() );
        bent( i -> { i.encryptAssertion = true; i.signAssertion = false; }, false );
    }

    @ParameterizedTest
    @ValueSource( strings = { "", "junk", "PHJvb3QvPg==" } )
    void junkIsRefused( final String message ) {
        assertRefused( browser().callback( "POST", Map.of( "SAMLResponse", message ) ) );
    }

    @ParameterizedTest
    @ValueSource( strings = { "", "junk", "PHJvb3QvPg==" } )
    void junkInTheAddressIsRefused( final String message ) {
        assertRefused( browser().callback( "GET", Map.of( "SAMLRequest", message ) ) );
    }

    @Test
    void anEmptyCallbackIsRefused() {
        assertRefused( browser().callback( "POST", Map.of() ) );
        assertRefused( browser().callback( "GET", Map.of() ) );
    }

    /** Entities from another file, which a parser must not read. */
    @Test
    void aDocumentTypeIsRefused() {
        final String xml = "<!DOCTYPE r [<!ENTITY x SYSTEM \"file:///etc/hostname\">]>"
                + new String( java.util.Base64.getDecoder().decode( idp().post() ), StandardCharsets.UTF_8 ).replaceFirst( "^<\\?xml[^>]*>", "" );
        assertRefused( browser().callback( "POST", Map.of( "SAMLResponse",
                java.util.Base64.getEncoder().encodeToString( xml.getBytes( StandardCharsets.UTF_8 ) ) ) ) );
    }

    // ---- the service provider metadata

    /** What the metadata file holds for a wiki that has had these callback addresses, the first one first. */
    private static String outline( final List< String > callbacks ) {
        final StringBuilder initiators = new StringBuilder();
        final StringBuilder signOuts = new StringBuilder();
        final StringBuilder consumers = new StringBuilder();
        for( final String callback : callbacks ) {
            initiators.append( "   RequestInitiator Binding=urn:oasis:names:tc:SAML:profiles:SSO:request-init Location=" ).append( callback ).append( '\n' );
            for( final String binding : List.of( "HTTP-POST", "HTTP-POST-SimpleSign", "HTTP-Redirect", "SOAP" ) ) {
                signOuts.append( "  SingleLogoutService Binding=urn:oasis:names:tc:SAML:2.0:bindings:" ).append( binding )
                        .append( " Location=" ).append( callback ).append( '\n' );
            }
            consumers.append( "  AssertionConsumerService Binding=" ).append( POST ).append( " Location=" ).append( callback )
                    .append( " index=" ).append( callbacks.indexOf( callback ) ).append( '\n' );
        }
        return """
                EntityDescriptor entityID=wikantik-sp
                 Extensions
                  SigningMethod Algorithm=http://www.w3.org/2001/04/xmldsig-more#rsa-sha256
                  SigningMethod Algorithm=http://www.w3.org/2001/04/xmldsig-more#rsa-sha384
                  SigningMethod Algorithm=http://www.w3.org/2001/04/xmldsig-more#rsa-sha512
                  SigningMethod Algorithm=http://www.w3.org/2000/09/xmldsig#rsa-sha1
                  SigningMethod Algorithm=http://www.w3.org/2001/04/xmldsig-more#ecdsa-sha256
                  SigningMethod Algorithm=http://www.w3.org/2001/04/xmldsig-more#ecdsa-sha384
                  SigningMethod Algorithm=http://www.w3.org/2001/04/xmldsig-more#ecdsa-sha512
                  SigningMethod Algorithm=http://www.w3.org/2001/04/xmldsig-more#ecdsa-sha1
                  SigningMethod Algorithm=http://www.w3.org/2000/09/xmldsig#dsa-sha1
                  SigningMethod Algorithm=http://www.w3.org/2001/04/xmldsig-more#hmac-sha256
                  SigningMethod Algorithm=http://www.w3.org/2001/04/xmldsig-more#hmac-sha384
                  SigningMethod Algorithm=http://www.w3.org/2001/04/xmldsig-more#hmac-sha512
                  SigningMethod Algorithm=http://www.w3.org/2000/09/xmldsig#hmac-sha1
                  DigestMethod Algorithm=http://www.w3.org/2001/04/xmlenc#sha256
                  DigestMethod Algorithm=http://www.w3.org/2001/04/xmldsig-more#sha384
                  DigestMethod Algorithm=http://www.w3.org/2000/09/xmldsig#sha1
                 SPSSODescriptor AuthnRequestsSigned=false WantAssertionsSigned=false protocolSupportEnumeration=urn:oasis:names:tc:SAML:2.0:protocol
                  Extensions
                """ + initiators + """
                  KeyDescriptor use=signing
                   KeyInfo
                    X509Data
                     X509Certificate
                  KeyDescriptor use=encryption
                   KeyInfo
                    X509Data
                     X509Certificate
                """ + signOuts + """
                  NameIDFormat: urn:oasis:names:tc:SAML:2.0:nameid-format:transient
                  NameIDFormat: urn:oasis:names:tc:SAML:2.0:nameid-format:persistent
                  NameIDFormat: urn:oasis:names:tc:SAML:1.1:nameid-format:emailAddress
                  NameIDFormat: urn:oasis:names:tc:SAML:1.1:nameid-format:unspecified
                """ + consumers;
    }

    @Test
    void theMetadataFileSaysExactlyThis() throws Exception {
        final Path file = files.resolve( "made/sp-metadata.xml" );
        settings.setProperty( SSOConfig.PROP_SAML_SP_METADATA_PATH, file.toString() );
        browser();
        assertFalse( Files.exists( file ), "written at the first sign-in" );
        browser().login( Map.of() );
        final Element entity = xml( Files.readAllBytes( file ) );
        assertEquals( outline( List.of( CALLBACK ) ), String.join( "\n", outline( entity, "" ) ) + "\n" );
        final String certificate = entity.getElementsByTagNameNS( "http://www.w3.org/2000/09/xmldsig#", "X509Certificate" ).item( 0 ).getTextContent();
        assertEquals( SamlTestIdp.WIKI.pem(), certificate.replaceAll( "\\s", "" ) );
        final long days = Duration.between( Instant.now(), Instant.parse( entity.getAttribute( "validUntil" ) ) ).toDays();
        assertTrue( days > 7_290 && days <= 7_300, days + " days" );
    }

    /**
     * An administrator's edits and earlier addresses stay in the file and the current address is added to it. The first
     * address in it is the one a request names, and a response to either is accepted.
     */
    @Test
    void anExistingMetadataFileIsAddedTo() throws Exception {
        final String old = "https://old.example/sso/callback";
        final Path file = files.resolve( "sp-metadata.xml" );
        settings.setProperty( SSOConfig.PROP_SAML_SP_METADATA_PATH, file.toString() );
        final SsoTestBrowser earlier = new SsoTestBrowser( new SSOConfig( settings, old ), loginOptions );
        earlier.login( Map.of() );
        earlier.close();
        assertEquals( outline( List.of( old ) ), String.join( "\n", outline( xml( Files.readAllBytes( file ) ), "" ) ) + "\n" );

        final Map< String, String > sent = SsoTestBrowser.query( browser().login( Map.of() ).getRedirectedUrl() );
        assertEquals( outline( List.of( old, CALLBACK ) ), String.join( "\n", outline( xml( Files.readAllBytes( file ) ), "" ) ) + "\n" );
        assertTrue( SsoRegisteredAddressTest.request( sent ).contains( "AssertionConsumerServiceURL=\"" + old + "\"" ) );
        assertEquals( CALLBACK, sent.get( "RelayState" ) );
        bent( i -> { }, true );
        bent( i -> { i.destination = old; i.recipient = old; }, true );
        bent( i -> i.recipient = old, false );

        final String after = Files.readString( file );
        browser.close();
        browser = null;
        browser().login( Map.of() );
        assertEquals( after, Files.readString( file ), "nothing new, nothing written" );
    }

    /** The wiki does not overwrite a file that is not its own, and does not go on without what an administrator wrote. */
    @ParameterizedTest
    @ValueSource( strings = { "not XML", "<root/>", "another wiki" } )
    void aMetadataFileThatIsNotTheWikisStartsNothing( final String content ) throws Exception {
        final Path file = files.resolve( "sp-metadata.xml" );
        settings.setProperty( SSOConfig.PROP_SAML_SP_METADATA_PATH, file.toString() );
        String text = content;
        if( "another wiki".equals( content ) ) {
            browser().login( Map.of() );
            text = Files.readString( file ).replace( "entityID=\"wikantik-sp\"", "entityID=\"another-sp\"" );
            assertTrue( text.contains( "another-sp" ), text );
            browser.close();
            browser = null;
        }
        Files.writeString( file, text );
        assertEquals( NOT_STARTED, browser().login( Map.of() ).getRedirectedUrl() );
        assertEquals( text, Files.readString( file ) );
    }

    // ---- a sign-out at the provider

    private static String signOut( final boolean signed, final String issuer ) throws Exception {
        final var request = signOutRequest( issuer, "<samlp:SessionIndex>idp-session</samlp:SessionIndex>" );
        if( signed ) {
            idp().sign( request );
        }
        return SamlTestIdp.encoded( request );
    }

    private static org.opensaml.saml.saml2.core.LogoutRequest signOutRequest( final String issuer, final String session ) throws Exception {
        return ( org.opensaml.saml.saml2.core.LogoutRequest ) SamlTestIdp.read( "<samlp:LogoutRequest "
                + "xmlns:samlp=\"urn:oasis:names:tc:SAML:2.0:protocol\" xmlns:saml=\"urn:oasis:names:tc:SAML:2.0:assertion\" Version=\"2.0\" "
                + "ID=\"the-request\" IssueInstant=\"" + Instant.now() + "\" Destination=\"" + CALLBACK + "\"><saml:Issuer>" + issuer
                + "</saml:Issuer><saml:NameID>alice-name-id</saml:NameID>" + session + "</samlp:LogoutRequest>" );
    }

    /**
     * The metadata offers the callback as sign-out address too. A request there is answered and the assertion is
     * forgotten, but the wiki session goes on: a sign-out at a SAML provider is not followed (SingleSignOn.md).
     */
    @Test
    void aSignOutRequestIsAnsweredButSignsNobodyOut() throws Exception {
        assertSignedIn( post( idp() ) );
        final var session = browser.session;
        final MockHttpServletResponse response = browser.callback( "POST",
                Map.of( "SAMLRequest", signOut( true, SamlTestIdp.ENTITY ), "RelayState", "x\"y" ) );
        assertEquals( 200, response.getStatus() );
        assertNull( response.getHeader( "Location" ) );
        assertTrue( response.getContentType().startsWith( "text/html" ), response.getContentType() );
        assertEquals( "no-cache, no-store", response.getHeader( "Cache-Control" ) );
        assertFalse( session.isInvalid() );
        assertNull( StoredAssertion.in( session ) );

        final String form = response.getContentAsString();
        final Map< String, String > fields = new HashMap<>();
        final var field = java.util.regex.Pattern.compile( "<input type=\"hidden\" name=\"(\\w+)\" value=\"([^\"]*)\"" ).matcher( form );
        while( field.find() ) {
            fields.put( field.group( 1 ), org.apache.commons.text.StringEscapeUtils.unescapeHtml4( field.group( 2 ) ) );
        }
        assertEquals( "x\"y", fields.get( "RelayState" ) );
        assertTrue( org.apache.commons.text.StringEscapeUtils.unescapeHtml4( form ).contains( "<form action=\"" + SamlTestIdp.SSO_ADDRESS + "\" method=\"post\"" ), form );
        assertEquals( List.of( "LogoutResponse Destination=" + SamlTestIdp.SSO_ADDRESS + " InResponseTo=the-request Version=2.0",
                " Issuer: wikantik-sp", " Status", "  StatusCode Value=urn:oasis:names:tc:SAML:2.0:status:Success" ),
                outline( xml( java.util.Base64.getDecoder().decode( fields.get( "SAMLResponse" ) ) ), "" ) );
    }

    @Test
    void aSignOutRequestOfAStrangerIsRefused() throws Exception {
        assertSignedIn( post( idp() ) );
        final MockHttpServletResponse response = browser.callback( "POST", Map.of( "SAMLRequest", signOut( true, "https://another.example" ) ) );
        assertEquals( FAILED, response.getHeader( "Location" ) );
        assertEquals( "alice-name-id", StoredAssertion.in( browser.session ).id() );
    }

    /** A session id cannot be guessed, a person's name can. */
    @Test
    void anUnsignedSignOutRequestMustNameTheSession() throws Exception {
        assertSignedIn( post( idp() ) );
        final MockHttpServletResponse byName = browser.callback( "POST",
                Map.of( "SAMLRequest", SamlTestIdp.encoded( signOutRequest( SamlTestIdp.ENTITY, "" ) ) ) );
        assertEquals( FAILED, byName.getHeader( "Location" ) );
        assertEquals( "alice-name-id", StoredAssertion.in( browser.session ).id() );

        final var session = browser.session;
        assertEquals( 200, browser.callback( "POST", Map.of( "SAMLRequest", signOut( false, SamlTestIdp.ENTITY ) ) ).getStatus() );
        assertNull( StoredAssertion.in( session ) );
    }

    @Test
    void aSignOutRequestSignedByAStrangerIsRefused() throws Exception {
        assertSignedIn( post( idp() ) );
        final var request = signOutRequest( SamlTestIdp.ENTITY, "<samlp:SessionIndex>idp-session</samlp:SessionIndex>" );
        final SamlTestIdp stranger = idp();
        stranger.signer = SamlTestIdp.STRANGER;
        stranger.sign( request );
        assertEquals( FAILED, browser.callback( "POST", Map.of( "SAMLRequest", SamlTestIdp.encoded( request ) ) ).getHeader( "Location" ) );
        assertEquals( "alice-name-id", StoredAssertion.in( browser.session ).id() );
    }

    /** With the Redirect binding the message is compressed and the signature is one over the parameters. */
    @Test
    void aSignOutRequestMayComeAsARedirect() throws Exception {
        for( final boolean genuine : new boolean[] { false, true } ) {
            assertSignedIn( postAfresh( idp() ) );
            final var session = browser.session;
            final java.util.zip.Deflater raw = new java.util.zip.Deflater( java.util.zip.Deflater.DEFAULT_COMPRESSION, true );
            final var packed = new java.io.ByteArrayOutputStream();
            try( var out = new java.util.zip.DeflaterOutputStream( packed, raw ) ) {
                out.write( java.util.Base64.getDecoder().decode( signOut( false, SamlTestIdp.ENTITY ) ) );
            }
            final Map< String, String > sent = new java.util.LinkedHashMap<>();
            sent.put( "SAMLRequest", java.util.Base64.getEncoder().encodeToString( packed.toByteArray() ) );
            sent.put( "RelayState", "a b" );
            sent.put( "SigAlg", "http://www.w3.org/2001/04/xmldsig-more#rsa-sha256" );
            final java.security.Signature signature = java.security.Signature.getInstance( "SHA256withRSA" );
            signature.initSign( ( genuine ? SamlTestIdp.KEY : SamlTestIdp.STRANGER ).keys().getPrivate() );
            signature.update( OidcTestProvider.encode( sent ).getBytes( StandardCharsets.UTF_8 ) );
            sent.put( "Signature", java.util.Base64.getEncoder().encodeToString( signature.sign() ) );

            final MockHttpServletResponse response = browser.callback( "GET", sent );
            if( genuine ) {
                assertEquals( 200, response.getStatus() );
                assertTrue( response.getContentAsString().contains( "SAMLResponse" ) );
                assertNull( StoredAssertion.in( session ) );
            } else {
                assertEquals( FAILED, response.getHeader( "Location" ) );
                assertEquals( "alice-name-id", StoredAssertion.in( session ).id() );
            }
        }
    }

    @Test
    void aSignOutRequestFromAnotherBrowserForgetsTheAssertionToo() throws Exception {
        assertSignedIn( post( idp() ) );
        final var session = browser.session;
        browser.session = null;
        assertEquals( 200, browser.callback( "POST", Map.of( "SAMLRequest", signOut( true, SamlTestIdp.ENTITY ) ) ).getStatus() );
        assertFalse( session.isInvalid() );
        assertNull( StoredAssertion.in( session ) );
    }

    /** Without a session in the assertion the person's name stands for it, sent openly or encrypted. */
    @ParameterizedTest
    @ValueSource( booleans = { false, true } )
    void aSignOutRequestMayNameThePerson( final boolean encrypted ) throws Exception {
        final SamlTestIdp idp = idp();
        idp.sessionIndex = null;
        assertSignedIn( post( idp ) );
        final var session = browser.session;
        assertEquals( 200, browser.callback( "POST", Map.of( "SAMLRequest", signOutByName( "somebody-else", encrypted ) ) ).getStatus() );
        assertEquals( "alice-name-id", StoredAssertion.in( session ).id() );
        assertEquals( 200, browser.callback( "POST", Map.of( "SAMLRequest", signOutByName( "alice-name-id", encrypted ) ) ).getStatus() );
        assertNull( StoredAssertion.in( session ) );
    }

    @Test
    void aSignOutRequestWithANameThatCannotBeDecryptedIsRefused() throws Exception {
        assertSignedIn( post( idp() ) );
        SamlTestIdp.writeKeystore( files, "JKS", SamlTestIdp.STRANGER );
        final SsoTestBrowser other = new SsoTestBrowser( new SSOConfig( settings, CALLBACK ), loginOptions );
        assertEquals( FAILED, other.callback( "POST", Map.of( "SAMLRequest", signOutByName( "alice-name-id", true ) ) ).getHeader( "Location" ) );
        other.close();
    }

    private static String signOutByName( final String name, final boolean encrypted ) throws Exception {
        final var request = signOutRequest( SamlTestIdp.ENTITY, "" );
        request.getNameID().setValue( name );
        if( encrypted ) {
            // Read by itself, so that it brings its namespace along.
            final var closed = SamlTestIdp.encrypter().encrypt( ( org.opensaml.saml.saml2.core.NameID ) SamlTestIdp.read(
                    "<saml:NameID xmlns:saml=\"urn:oasis:names:tc:SAML:2.0:assertion\">" + name + "</saml:NameID>" ) );
            request.setNameID( null );
            request.setEncryptedID( closed );
        }
        idp().sign( request );
        return SamlTestIdp.encoded( request );
    }

    private static String packed( final String message ) throws Exception {
        final java.util.zip.Deflater raw = new java.util.zip.Deflater( java.util.zip.Deflater.DEFAULT_COMPRESSION, true );
        final var packed = new java.io.ByteArrayOutputStream();
        try( var out = new java.util.zip.DeflaterOutputStream( packed, raw ) ) {
            out.write( java.util.Base64.getDecoder().decode( message ) );
        }
        return java.net.URLEncoder.encode( java.util.Base64.getEncoder().encodeToString( packed.toByteArray() ), StandardCharsets.UTF_8 );
    }

    /** What the provider signs with the Redirect binding, and its signature. */
    private static String signedQuery( final String message ) throws Exception {
        final String signed = "SAMLRequest=" + message + "&RelayState=genuine&SigAlg="
                + java.net.URLEncoder.encode( "http://www.w3.org/2001/04/xmldsig-more#rsa-sha256", StandardCharsets.UTF_8 );
        final java.security.Signature signature = java.security.Signature.getInstance( "SHA256withRSA" );
        signature.initSign( SamlTestIdp.KEY.keys().getPrivate() );
        signature.update( signed.getBytes( StandardCharsets.UTF_8 ) );
        return signed + "&Signature=" + java.net.URLEncoder.encode( java.util.Base64.getEncoder().encodeToString( signature.sign() ), StandardCharsets.UTF_8 );
    }

    /**
     * The signature is one over the text of the address, so the message in it must be the one that is acted on. Each of
     * these has a genuine request about another session and, under a name the container reads as well, a forged one.
     */
    @ParameterizedTest
    @ValueSource( strings = { "GENUINE&SAMLResponse=FORGED", "SAMLResponse=FORGED&GENUINE", "%53AMLRequest=FORGED&GENUINE", "GENUINE&%53AMLRequest=FORGED",
            "SAMLRequest=FORGED&GENUINE", "GENUINE&SAMLRequest=FORGED", "%53AMLResponse=FORGED&GENUINE", "GENUINE&RelayState=forged",
            "Rel%61yState=forged&GENUINE", "GENUINE&SigAlg=forged", "S%69gAlg=forged&GENUINE", "GENUINE&Signature=forged", "Signatur%65=forged&GENUINE" } )
    void theMessageActedOnIsTheOneThatIsSigned( final String query ) throws Exception {
        assertSignedIn( post( idp() ) );
        final String genuine = signedQuery( packed( SamlTestIdp.encoded(
                signOutRequest( SamlTestIdp.ENTITY, "<samlp:SessionIndex>another-session</samlp:SessionIndex>" ) ) ) );
        final String forged = packed( signOut( false, SamlTestIdp.ENTITY ) );
        assertEquals( FAILED, browser.callback( query.replace( "GENUINE", genuine ).replace( "FORGED", forged ) ).getHeader( "Location" ) );
        assertEquals( "alice-name-id", StoredAssertion.in( browser.session ).id() );

        final MockHttpServletResponse alone = browser.callback( genuine + "&other=x&other=y" );
        assertEquals( 200, alone.getStatus(), "without the forgery it is accepted" );
        assertTrue( alone.getContentAsString().contains( "genuine" ), "with its RelayState" );
    }

    /** Two signatures, one in the message and one over the address, must both be right. */
    @Test
    void aSignatureOverTheAddressCountsAlsoWhenTheMessageIsSignedItself() throws Exception {
        assertSignedIn( post( idp() ) );
        final String good = signedQuery( packed( signOut( true, SamlTestIdp.ENTITY ) ) );
        assertEquals( FAILED, browser.callback( good.replace( "RelayState=genuine", "RelayState=forged" ) ).getHeader( "Location" ) );
        assertEquals( "alice-name-id", StoredAssertion.in( browser.session ).id() );
        assertEquals( 200, browser.callback( good ).getStatus() );
    }

    // ---- the provider's metadata while the wiki runs

    @Test
    void providerMetadataIsNotUsedPastItsEnd() throws Exception {
        final Instant end = Instant.now().plusSeconds( 4 );
        changeProviderMetadata( " entityID=", " validUntil=\"" + end + "\" entityID=" );
        assertTrue( browser().login( Map.of() ).getRedirectedUrl().startsWith( SamlTestIdp.SSO_ADDRESS + "?" ) );
        bent( i -> { }, true );
        Thread.sleep( Math.max( 0, Duration.between( Instant.now(), end ).toMillis() ) + 100 );
        assertEquals( NOT_STARTED, browser.login( Map.of() ).getRedirectedUrl() );
        bent( i -> { }, false );
        assertEquals( FAILED, browser.callback( "POST", Map.of( "SAMLRequest", signOut( true, SamlTestIdp.ENTITY ) ) ).getHeader( "Location" ) );
    }

    /** The part about sign-ins may have an end of its own. */
    @Test
    void theProvidersRoleIsNotTrustedPastItsEnd() throws Exception {
        final Instant end = Instant.now().plusSeconds( 4 );
        changeProviderMetadata( " WantAuthnRequestsSigned=", " validUntil=\"" + end + "\" WantAuthnRequestsSigned=" );
        bent( i -> { }, true );
        Thread.sleep( Math.max( 0, Duration.between( Instant.now(), end ).toMillis() ) + 100 );
        bent( i -> { }, false );
    }

    /** The provider replaces its metadata in time or, as here, a little late. */
    @Test
    void renewedProviderMetadataIsRead() throws Exception {
        final Path metadata = Path.of( settings.getProperty( SSOConfig.PROP_SAML_IDP_METADATA ) );
        final String good = Files.readString( metadata );
        final Instant end = Instant.now().plusSeconds( 3 );
        changeProviderMetadata( " entityID=", " validUntil=\"" + end + "\" entityID=" );
        bent( i -> { }, true );
        Thread.sleep( Math.max( 0, Duration.between( Instant.now(), end ).toMillis() ) + 100 );
        bent( i -> { }, false );
        Files.writeString( metadata, good );
        String address = NOT_STARTED;
        for( int i = 0; i < 50 && NOT_STARTED.equals( address ); i++ ) {
            Thread.sleep( 200 );
            address = browser.login( Map.of() ).getRedirectedUrl();
        }
        assertTrue( address.startsWith( SamlTestIdp.SSO_ADDRESS + "?" ), address );
        bent( i -> { }, true );
    }

    /** What a provider may write in place of a certificate. */
    @Test
    void aKeyWithoutACertificateIsAKey() throws Exception {
        final java.security.interfaces.RSAPublicKey key = ( java.security.interfaces.RSAPublicKey ) SamlTestIdp.KEY.keys().getPublic();
        final java.util.function.Function< java.math.BigInteger, String > number = n -> {
            final byte[] all = n.toByteArray();
            return java.util.Base64.getEncoder().encodeToString( all[ 0 ] == 0 ? java.util.Arrays.copyOfRange( all, 1, all.length ) : all );
        };
        changeProviderMetadata( "<ds:X509Data>", "<ds:KeyValue><ds:RSAKeyValue><ds:Modulus>" + number.apply( key.getModulus() ) + "</ds:Modulus><ds:Exponent>"
                + number.apply( key.getPublicExponent() ) + "</ds:Exponent></ds:RSAKeyValue></ds:KeyValue><!--" );
        changeProviderMetadata( "</ds:X509Data>", "-->" );
        bent( i -> { }, true );
        bent( i -> i.signer = SamlTestIdp.STRANGER, false );
        assertEquals( 200, browser.callback( "POST", Map.of( "SAMLRequest", signOut( true, SamlTestIdp.ENTITY ) ) ).getStatus() );
    }

    @Test
    void ofAChainOfCertificatesOnlyTheProvidersOwnSigns() throws Exception {
        changeProviderMetadata( "</ds:X509Certificate>", "</ds:X509Certificate><ds:X509Certificate>" + SamlTestIdp.STRANGER.pem() + "</ds:X509Certificate>" );
        bent( i -> { }, true );
        bent( i -> i.signer = SamlTestIdp.STRANGER, false );
    }

    // ---- what requests are signed with

    /**
     * The kind of the wiki's key decides, and the wiki's own metadata: an administrator may take algorithms out of that
     * file. What the provider's metadata lists has never made a difference.
     */
    @ParameterizedTest
    @CsvSource( {
            "RSA,   '',                                                xmldsig-more#rsa-sha256",
            "EC,    '',                                                xmldsig-more#ecdsa-sha256",
            "EC384, '',                                                xmldsig-more#ecdsa-sha256",
            "RSA,   xmldsig-more#rsa-sha512,                           xmldsig-more#rsa-sha512",
            "EC,    xmldsig-more#ecdsa-sha384,                         xmldsig-more#ecdsa-sha384",
            "EC,    xmldsig-more#rsa-sha512 xmldsig-more#ecdsa-sha512, xmldsig-more#ecdsa-sha512",
            "RSA,   xmldsig-more#ecdsa-sha256,                         xmldsig-more#rsa-sha256",
            "RSA,   xmldsig#rsa-sha1,                                  xmldsig#rsa-sha1" } )
    void theWikisKeyAndMetadataChooseTheAlgorithm( final String kind, final String listed, final String chosen ) throws Exception {
        final SamlTestIdp.Identity wiki = "RSA".equals( kind ) ? SamlTestIdp.WIKI : "EC".equals( kind ) ? SamlTestIdp.EC_WIKI : SamlTestIdp.EC_384_WIKI;
        SamlTestIdp.writeKeystore( files, "JKS", wiki );
        changeProviderMetadata( "WantAuthnRequestsSigned=\"false\"", "WantAuthnRequestsSigned=\"true\"" );
        changeProviderMetadata( "<md:KeyDescriptor", "<md:Extensions xmlns:alg=\"urn:oasis:names:tc:SAML:metadata:algsupport\"><alg:SigningMethod Algorithm=\""
                + algorithm( "xmldsig-more#rsa-sha384" ) + "\"/></md:Extensions><md:KeyDescriptor" );
        final Path file = files.resolve( "sp-metadata.xml" );
        settings.setProperty( SSOConfig.PROP_SAML_SP_METADATA_PATH, file.toString() );
        if( !listed.isEmpty() ) {
            browser().login( Map.of() );
            String own = Files.readString( file );
            for( final String one : List.of( "xmldsig-more#rsa-sha256", "xmldsig-more#rsa-sha384", "xmldsig-more#rsa-sha512", "xmldsig#rsa-sha1",
                    "xmldsig-more#ecdsa-sha256", "xmldsig-more#ecdsa-sha384", "xmldsig-more#ecdsa-sha512", "xmldsig-more#ecdsa-sha1" ) ) {
                if( !List.of( listed.split( " " ) ).contains( one ) ) {
                    final String without = own.replaceFirst( "<\\w+:SigningMethod [^>]*" + java.util.regex.Pattern.quote( algorithm( one ) ) + "\"[^>]*/>", "" );
                    assertNotEquals( own, without );
                    own = without;
                }
            }
            Files.writeString( file, own );
            browser.close();
            browser = null;
        }
        final String address = browser().login( Map.of() ).getRedirectedUrl();
        if( chosen.isEmpty() ) {
            assertEquals( NOT_STARTED, address );
            return;
        }
        final Map< String, String > sent = SsoTestBrowser.query( address );
        assertEquals( algorithm( chosen ), sent.get( "SigAlg" ) );
        assertTrue( org.opensaml.xmlsec.crypto.XMLSigningUtil.verifyWithURI(
                org.opensaml.security.credential.CredentialSupport.getSimpleCredential( wiki.certificate(), null ), sent.get( "SigAlg" ),
                java.util.Base64.getDecoder().decode( sent.get( "Signature" ) ),
                address.substring( address.indexOf( '?' ) + 1, address.indexOf( "&Signature=" ) ).getBytes( StandardCharsets.UTF_8 ) ) );
        bent( i -> { }, true );
    }

    private static String algorithm( final String name ) {
        return ( name.startsWith( "xmldsig#" ) ? "http://www.w3.org/2000/09/" : "http://www.w3.org/2001/04/" ) + name;
    }

    // ---- more about responses

    /** The signature is about the characters, whichever way the message writes them down. */
    @ParameterizedTest
    @ValueSource( strings = { "ISO-8859-1", "UTF-16", "UTF-8" } )
    void aMessageMayDeclareItsEncoding( final String encoding ) {
        final SamlTestIdp idp = idp();
        idp.attributes = SamlTestIdp.attribute( "username", null, "alice" ) + SamlTestIdp.attribute( "cn", null, "J\u00fcrgen \u00c5s" );
        final String xml = new String( java.util.Base64.getDecoder().decode( idp.post() ), StandardCharsets.UTF_8 ).replaceFirst( "^<\\?xml.*?\\?>", "" );
        final byte[] sent = ( "<?xml version=\"1.0\" encoding=\"" + encoding + "\"?>" + xml ).getBytes( java.nio.charset.Charset.forName( encoding ) );
        assertSignedIn( browser().callback( "POST", Map.of( "SAMLResponse", java.util.Base64.getEncoder().encodeToString( sent ) ) ) );
        assertEquals( "J\u00fcrgen \u00c5s", SSOLoginModule.firstScalar( StoredAssertion.in( browser.session ).attributes().get( "cn" ) ) );
    }

    /** Somebody who has seen a response, but cannot sign one, must not be able to use it up. */
    @Test
    void aForgedResponseDoesNotUseUpTheGenuineOne() {
        final SamlTestIdp genuine = idp();
        final SamlTestIdp forged = idp();
        forged.responseId = genuine.responseId;
        forged.assertionId = genuine.assertionId;
        forged.signAssertion = false;
        assertRefused( postAfresh( forged ) );
        forged.signAssertion = true;
        forged.signer = SamlTestIdp.STRANGER;
        assertRefused( postAfresh( forged ) );
        forged.signResponse = true;
        assertRefused( postAfresh( forged ) );
        assertSignedIn( postAfresh( genuine ) );
        assertRefused( postAfresh( genuine ) );
    }

    @Test
    void anIdMayBeLongAndIsStillGoodOnlyOnce() {
        final SamlTestIdp idp = idp();
        idp.responseId = "_" + "r".repeat( 50_000 );
        idp.assertionId = "_" + "a".repeat( 50_000 );
        assertSignedIn( postAfresh( idp ) );
        assertRefused( postAfresh( idp ) );
        idp.responseId = SamlTestIdp.id();
        assertRefused( postAfresh( idp ) );
    }

    /** The provider's signature around it does not make an assertion of somebody else good. */
    @Test
    void aSignedResponseVouchesOnlyForTheProvidersOwnAssertions() {
        bent( i -> { i.signResponse = true; i.signAssertion = false; }, true );
        bent( i -> { i.signResponse = true; i.signAssertion = false; i.assertionIssuer = "https://another.example"; }, false );
        bent( i -> { i.signResponse = true; i.signAssertion = false; i.responseIssuer = "https://another.example"; }, false );
    }
}
