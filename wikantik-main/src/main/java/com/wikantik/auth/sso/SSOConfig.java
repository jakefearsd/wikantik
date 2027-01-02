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

import com.wikantik.auth.AdministrationLimit;
import com.wikantik.util.CredentialAddress;
import com.wikantik.auth.login.CookieAuthenticationLoginModule;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.security.Principal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;

/**
 * Reads SSO configuration from {@code wikantik.properties} and builds the
 * OIDC and/or SAML {@link SsoClient}s it asks for.
 *
 * @since 3.1
 */
public class SSOConfig {

    private static final Logger LOG = LogManager.getLogger( SSOConfig.class );

    /** Property for enabling SSO. */
    public static final String PROP_SSO_ENABLED = "wikantik.sso.enabled";

    /** Property for SSO type: "oidc", "saml", or "both". */
    public static final String PROP_SSO_TYPE = "wikantik.sso.type";

    /** OIDC discovery URI. */
    public static final String PROP_OIDC_DISCOVERY_URI = "wikantik.sso.oidc.discoveryUri";

    /** OIDC client ID. */
    public static final String PROP_OIDC_CLIENT_ID = "wikantik.sso.oidc.clientId";

    /** OIDC client secret. */
    public static final String PROP_OIDC_CLIENT_SECRET = "wikantik.sso.oidc.clientSecret";

    /** OIDC scopes. */
    public static final String PROP_OIDC_SCOPE = "wikantik.sso.oidc.scope";

    /**
     * The provider a broker should send readers straight to, sent as {@code kc_idp_hint} (Keycloak). Blank: not sent.
     */
    public static final String PROP_OIDC_IDP_HINT = "wikantik.sso.oidc.idpHint";

    /** SAML IdP metadata path. */
    public static final String PROP_SAML_IDP_METADATA = "wikantik.sso.saml.identityProviderMetadataPath";

    /** SAML SP entity ID. */
    public static final String PROP_SAML_SP_ENTITY_ID = "wikantik.sso.saml.serviceProviderEntityId";

    /** SAML keystore path. */
    public static final String PROP_SAML_KEYSTORE_PATH = "wikantik.sso.saml.keystorePath";

    /** SAML keystore password. */
    public static final String PROP_SAML_KEYSTORE_PASSWORD = "wikantik.sso.saml.keystorePassword";

    /** SAML private key password. */
    public static final String PROP_SAML_PRIVATE_KEY_PASSWORD = "wikantik.sso.saml.privateKeyPassword";

    /**
     * SAML AuthnRequest binding type. Controls which binding is used for
     * sending the AuthnRequest to the IdP's SingleSignOnService. The value must
     * match a binding the IdP advertises in its metadata.
     *
     * <p>HTTP-Redirect ({@code urn:oasis:names:tc:SAML:2.0:bindings:HTTP-Redirect})
     * is the supported and recommended binding — the SSORedirectServlet issues a
     * 302 redirect carrying the AuthnRequest as a query parameter, which is what
     * all major IdPs expect. HTTP-POST AuthnRequest (form-post content action) is
     * not supported by the current redirect servlet implementation; do not configure
     * {@code urn:oasis:names:tc:SAML:2.0:bindings:HTTP-POST} here unless the
     * redirect servlet is extended to render form-post content.
     */
    public static final String PROP_SAML_AUTHN_REQUEST_BINDING = "wikantik.sso.saml.authnRequestBindingType";

    /**
     * Optional path of the SP metadata XML file. When set, the wiki writes the
     * SP's {@code SPSSODescriptor} (including the registered ACS URL) to this file
     * and re-reads it on restart, see {@link SamlServiceProvider}. Without this,
     * the SP metadata is held only in memory.
     *
     * <p>For IT environments, set this to a writable path inside the build's
     * {@code target/} directory (e.g.
     * {@code ${project.build.directory}/test-classes/sp-metadata.xml}).
     */
    public static final String PROP_SAML_SP_METADATA_PATH = "wikantik.sso.saml.serviceProviderMetadataPath";

    /** Auto-provisioning enabled. */
    public static final String PROP_AUTO_PROVISION = "wikantik.sso.autoProvision";

    /** IdP claim treated as the immutable identity (account link key). */
    public static final String PROP_SSO_IDENTITY_CLAIM = "wikantik.sso.identityClaim";

    /**
     * The claim a person's existing account is linked by when a broker issues subjects of its own: the broker's copy
     * of the subject used before (for example {@code google_sub}). Blank: the identity claim itself.
     */
    public static final String PROP_ACCOUNT_LINK_CLAIM = "wikantik.sso.accountLinkClaim";

    /** Claim mapping prefix for IdP attribute to account field mapping. */
    public static final String PREFIX_CLAIM_MAPPING = "wikantik.sso.claimMapping.";

    /** The SSO callback URL path. */
    public static final String CALLBACK_PATH = "/sso/callback";

    /** Default OIDC scopes. */
    static final String DEFAULT_SCOPE = "openid profile email";

    /** The binding of a request when none is set; not the one the wiki can send, see {@link #PROP_SAML_AUTHN_REQUEST_BINDING}. */
    private static final String DEFAULT_SAML_BINDING = "urn:oasis:names:tc:SAML:2.0:bindings:HTTP-POST";

    /** The request parameter that chooses a client, on {@code /sso/login} and on the callback. */
    static final String PARAM_CLIENT_NAME = "client_name";

    private final boolean enabled;
    private final String ssoType;
    private final boolean autoProvision;
    private final String claimLoginName;
    private final String claimFullName;
    private final String claimEmail;
    private final String identityClaim;
    private final String accountLinkClaim;
    private final String oidcClientId;
    private final String postLogoutUrl;
    /** The first one is used when a request names none; null when SSO is disabled. */
    private final List< SsoClient > clients;
    /** The OIDC provider and the check that it answers; both null when no OIDC client was built. */
    private OidcProvider oidcProvider;
    private SsoProviderCheck providerCheck;
    private final SsoSessions sessions = new SsoSessions( Clock.systemUTC() );
    private final SsoAssertions assertions = new SsoAssertions();
    private LogoutTokenSource logoutTokens;
    /** The provider for staff; null unless it is switched on. */
    private final StaffRealm staff;

    /**
     * Constructs a new SSOConfig from wiki properties. When SSO is enabled, a client whose required properties are
     * missing or invalid is logged at ERROR and left out, and an unrecognised {@link #PROP_SSO_TYPE} builds none,
     * so SSO stays enabled with fewer (possibly zero) clients and logins through the missing one cannot start;
     * construction itself never fails for that reason.
     *
     * @param props the wiki properties
     * @param callbackUrl the full URL for the SSO callback endpoint (e.g., "http://localhost:8080/sso/callback")
     */
    public SSOConfig( final Properties props, final String callbackUrl ) {
        this.enabled = Boolean.parseBoolean( props.getProperty( PROP_SSO_ENABLED, "false" ) );
        this.ssoType = props.getProperty( PROP_SSO_TYPE, "oidc" );
        this.autoProvision = Boolean.parseBoolean( props.getProperty( PROP_AUTO_PROVISION, "true" ) );
        this.claimLoginName = props.getProperty( PREFIX_CLAIM_MAPPING + "loginName", "preferred_username" );
        this.claimFullName = props.getProperty( PREFIX_CLAIM_MAPPING + "fullName", "name" );
        this.claimEmail = props.getProperty( PREFIX_CLAIM_MAPPING + "email", "email" );
        this.identityClaim = props.getProperty( PROP_SSO_IDENTITY_CLAIM, "sub" );
        this.accountLinkClaim = props.getProperty( PROP_ACCOUNT_LINK_CLAIM, "" ).trim();
        this.oidcClientId = props.getProperty( PROP_OIDC_CLIENT_ID );
        this.postLogoutUrl = callbackUrl != null && callbackUrl.endsWith( CALLBACK_PATH )
                ? callbackUrl.substring( 0, callbackUrl.length() - CALLBACK_PATH.length() ) + "/" : "/";

        this.staff = enabled ? StaffRealm.from( props, postLogoutUrl.substring( 0, postLogoutUrl.length() - 1 ),
                props.getProperty( PROP_OIDC_DISCOVERY_URI ) ).orElse( null ) : null;

        if( enabled ) {
            this.clients = buildClients( props, callbackUrl );
            LOG.info( "SSO enabled with type '{}', {} client(s) configured.", ssoType, clients.size() );
        } else {
            this.clients = null;
            LOG.info( "SSO is disabled." );
        }
    }

    private List< SsoClient > buildClients( final Properties props, final String callbackUrl ) {
        final List< SsoClient > built = new ArrayList<>();
        final boolean oidc = "oidc".equalsIgnoreCase( ssoType ) || "both".equalsIgnoreCase( ssoType );
        final boolean saml = "saml".equalsIgnoreCase( ssoType ) || "both".equalsIgnoreCase( ssoType );
        // The SAML client first, only because the OIDC client's address depends on whether there is one: see oidcCallback.
        final SsoClient samlClient = saml ? buildSamlClient( props, callbackUrl, "both".equalsIgnoreCase( ssoType ) ) : null;
        final SsoClient oidcClient = oidc ? buildOidcClient( props, oidcCallback( callbackUrl, samlClient != null ) ) : null;
        if( oidcClient != null ) {
            built.add( oidcClient );
        }
        if( samlClient != null ) {
            built.add( samlClient );
        }
        return List.copyOf( built );
    }

    /**
     * The OAuth redirect_uri. A provider such as Google compares it with a registered value and accepts no other, not
     * even with a parameter more, so for one client it is the plain callback address. When a SAML client shares the
     * callback, the address names the client, so that the callback can tell them apart; that is then the one to register.
     */
    private static String oidcCallback( final String callbackUrl, final boolean shared ) {
        return shared ? withClientName( callbackUrl, OidcSsoClient.NAME ) : callbackUrl;
    }

    private static String withClientName( final String callbackUrl, final String clientName ) {
        return callbackUrl + ( callbackUrl.contains( "?" ) ? "&" : "?" ) + PARAM_CLIENT_NAME + "=" + clientName;
    }

    /** Null when the settings do not make a client; the reason is logged. */
    private SsoClient buildOidcClient( final Properties props, final String redirectUri ) {
        final String discoveryUri = props.getProperty( PROP_OIDC_DISCOVERY_URI );
        final String clientId = props.getProperty( PROP_OIDC_CLIENT_ID );
        final String clientSecret = props.getProperty( PROP_OIDC_CLIENT_SECRET );
        final String scope = props.getProperty( PROP_OIDC_SCOPE, DEFAULT_SCOPE );

        if( StringUtils.isAnyBlank( discoveryUri, clientId, clientSecret ) ) {
            LOG.error( "OIDC SSO is enabled but missing required properties: {}, {}, {}",
                PROP_OIDC_DISCOVERY_URI, PROP_OIDC_CLIENT_ID, PROP_OIDC_CLIENT_SECRET );
            return null;
        }
        if( ProviderDocument.isInTheOpen( discoveryUri ) ) {
            // LOG.error justified: nobody can sign in through this provider until an administrator corrects the setting.
            LOG.error( "OIDC SSO is enabled but not available: {}", CredentialAddress.refusal( PROP_OIDC_DISCOVERY_URI ) );
            return null;
        }

        try {
            final OidcProvider provider = new OidcProvider( discoveryUri, clientId, clientSecret, scope, redirectUri,
                    issuer -> staff == null || !staff.isIssuer( issuer ) );
            final LogoutTokenSource tokens = new LogoutTokenSource( provider, clientId, this::isOidcProviderReachable );
            final SsoClient client = new OidcSsoClient( OidcSsoClient.NAME, provider, props.getProperty( PROP_OIDC_IDP_HINT, "" ).trim(), tokens );
            this.oidcProvider = provider;
            this.logoutTokens = tokens;
            this.providerCheck = new SsoProviderCheck( discoveryUri );
            LOG.info( "Configured OIDC client with discovery URI: {}", discoveryUri );
            return client;
        } catch( final Exception e ) {
            LOG.error( "Failed to configure OIDC client", e );
            return null;
        }
    }

    /** Null when the settings do not make a client; the reason is logged. */
    private static SsoClient buildSamlClient( final Properties props, final String callbackUrl, final boolean shared ) {
        final String idpMetadata = props.getProperty( PROP_SAML_IDP_METADATA );
        final String spEntityId = props.getProperty( PROP_SAML_SP_ENTITY_ID );

        if( StringUtils.isAnyBlank( idpMetadata, spEntityId ) ) {
            LOG.error( "SAML SSO is enabled but missing required properties: {}, {}",
                PROP_SAML_IDP_METADATA, PROP_SAML_SP_ENTITY_ID );
            return null;
        }
        if( ProviderDocument.isInTheOpen( idpMetadata ) ) {
            // LOG.error justified: nobody can sign in through this provider until an administrator corrects the setting.
            LOG.error( "SAML SSO is enabled but not available: {}", CredentialAddress.refusal( PROP_SAML_IDP_METADATA ) );
            return null;
        }

        try {
            // Type "both": the two clients share the callback, so the ACS names this one (see oidcCallback), also when
            // the OIDC client could not be built.
            final String acsUrl = shared ? withClientName( callbackUrl, SamlSsoClient.NAME ) : callbackUrl;
            final SsoClient client = new SamlSsoClient( new SamlSsoClient.Settings( spEntityId, acsUrl,
                    StringUtils.defaultIfBlank( props.getProperty( PROP_SAML_AUTHN_REQUEST_BINDING ), DEFAULT_SAML_BINDING ),
                    props.getProperty( PROP_SAML_KEYSTORE_PATH ), props.getProperty( PROP_SAML_KEYSTORE_PASSWORD ),
                    props.getProperty( PROP_SAML_PRIVATE_KEY_PASSWORD ), props.getProperty( PROP_SAML_SP_METADATA_PATH ) ), idpMetadata );
            LOG.info( "Configured SAML client with SP entity ID: {}", spEntityId );
            return client;
        } catch( final Exception e ) {
            LOG.error( "Failed to configure SAML client", e );
            return null;
        }
    }

    /** Returns {@code true} if SSO is enabled in the configuration. */
    public boolean isEnabled() {
        return enabled;
    }

    /** Returns the SSO type: "oidc", "saml", or "both". */
    public String getSsoType() {
        return ssoType;
    }

    /** Returns {@code true} if auto-provisioning of user profiles is enabled. */
    public boolean isAutoProvision() {
        return autoProvision;
    }

    /** The ways to sign in, OIDC before SAML; empty when none could be built, {@code null} if SSO is disabled. */
    List< SsoClient > clients() {
        return clients;
    }

    /** The client a sign-in uses: the one with this name, or the first one when {@code name} is blank. */
    Optional< SsoClient > clientFor( final String name ) {
        return StringUtils.isBlank( name ) ? clients().stream().findFirst() : named( name );
    }

    /**
     * The client an answer at the callback is for: the only one, whatever the answer says, or else the one it names.
     */
    Optional< SsoClient > clientAnswered( final String name ) {
        if( clients().size() == 1 ) {
            return clients().stream().findFirst();
        }
        return StringUtils.isBlank( name ) ? Optional.empty() : named( name );
    }

    /** The provider for staff; empty unless it is switched on. It is never one of {@link #clients()}. */
    Optional< StaffRealm > staff() {
        return Optional.ofNullable( staff );
    }

    /**
     * Ties the browser session of a sign-in that has just been completed to the provider's.
     *
     * @return false when the provider has ended it already
     */
    public boolean bindSignIn( final HttpServletRequest request, final String login ) {
        return sessions().bindSignIn( request, login, staff == null ? null : staff::isIssuer );
    }

    /** The check of the sign-out calls of whoever calls itself by that name; empty for a stranger. */
    Optional< LogoutTokenSource > logoutTokensOf( final String issuer ) {
        return staff().filter( s -> s.isIssuer( issuer ) ).flatMap( StaffRealm::logoutTokens )
                .or( () -> Optional.ofNullable( logoutTokens() ) );
    }

    /**
     * Until when the sign-in that this request completes, or restores from a remember-me record, may administer. There is
     * no limit when administrators have no provider of their own, or a password was used.
     *
     * @param config null without single sign-on
     * @param signedIn who; empty when nobody was signed in
     */
    public static AdministrationLimit administrationLimit( final SSOConfig config, final HttpServletRequest request,
                                                           final Set< Principal > signedIn, final boolean remembered ) {
        return config == null || config.staff == null || signedIn.isEmpty() ? AdministrationLimit.none()
                : config.administrationLimit( request, remembered );
    }

    private AdministrationLimit administrationLimit( final HttpServletRequest request, final boolean remembered ) {
        if( remembered ) {
            return request.getAttribute( CookieAuthenticationLoginModule.PASSWORD_LOGIN ) == null
                    ? AdministrationLimit.withheld() : AdministrationLimit.none();
        }
        final AdministrationLimit limit = staff.administrationLimit( SsoSignOut.idToken( request ).orElse( null ) );
        sessions().holdAdministration( request, limit );
        return limit;
    }

    /** The claim that joins a person from the staff provider to their account; empty for any other issuer. */
    Optional< String > staffLinkClaim( final String issuer ) {
        return staff().filter( s -> s.isIssuer( issuer ) ).map( StaffRealm::linkClaim );
    }

    /** True when staff can sign in through a provider of their own. */
    public boolean hasStaffSignIn() {
        return staff().flatMap( StaffRealm::client ).isPresent();
    }

    /**
     * The full address where staff sign in; present whenever a reader's sign-in gives no administration, so also while the
     * staff provider is not completely set up.
     */
    public Optional< String > staffLoginAddress() {
        return staff().map( s -> postLogoutUrl + "sso/staff/login" );
    }

    /** Where the staff provider describes itself; empty when staff cannot sign in through one. */
    public Optional< String > staffDiscoveryUri() {
        return staff().flatMap( StaffRealm::discoveryUri );
    }

    /** The assertions of the sign-ins that came through this configuration. */
    SsoAssertions assertions() {
        return assertions;
    }

    private Optional< SsoClient > named( final String name ) {
        final String wanted = name.trim().toLowerCase( Locale.ROOT );
        return clients().stream().filter( c -> wanted.equals( c.name().toLowerCase( Locale.ROOT ) ) ).findFirst();
    }

    /** Returns the IdP claim name mapped to the account's login name. */
    public String getClaimLoginName() {
        return claimLoginName;
    }

    /** Returns the IdP claim name mapped to the account's full name. */
    public String getClaimFullName() {
        return claimFullName;
    }

    /** Returns the IdP claim name mapped to the account's email. */
    public String getClaimEmail() {
        return claimEmail;
    }

    /** The claim an existing account is linked by, or "" for the identity claim itself. */
    public String getAccountLinkClaim() {
        return accountLinkClaim;
    }

    /** The OAuth client id, or null when none is configured. */
    String getOidcClientId() {
        return oidcClientId;
    }

    /** Where the provider sends the browser after a sign-out: the front page, exactly as registered with the provider. */
    String getPostLogoutUrl() {
        return postLogoutUrl;
    }

    /**
     * The address that ends the OIDC provider's session; empty when it names none (Google) or there is no OIDC client.
     * May read the discovery document, so it can fail while the provider is down.
     */
    Optional< String > endSessionEndpoint() {
        return oidcProvider == null ? Optional.empty()
                : Optional.ofNullable( oidcProvider.known().metadata().getEndSessionEndpointURI() ).map( java.net.URI::toString );
    }

    /** False while the OIDC provider does not answer; true when there is no OIDC client to check. */
    boolean isOidcProviderReachable() {
        return providerCheck == null || providerCheck.isReachable();
    }

    /** True when readers can sign in through an OIDC provider. */
    boolean hasOidcClient() {
        return oidcProvider != null;
    }

    /** The browser sessions that came from the OIDC provider. */
    public SsoSessions sessions() {
        return sessions;
    }

    /** Checks the OIDC provider's logout tokens; only to be asked when {@link #hasOidcClient()}. */
    LogoutTokenSource logoutTokens() {
        return logoutTokens;
    }

    /** Returns the IdP claim used as the immutable account-link identity. */
    public String getIdentityClaim() {
        return identityClaim;
    }
}
