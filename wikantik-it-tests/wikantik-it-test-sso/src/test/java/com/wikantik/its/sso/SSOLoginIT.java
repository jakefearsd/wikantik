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
package com.wikantik.its.sso;

import com.codeborne.selenide.Condition;
import com.codeborne.selenide.Selenide;
import com.codeborne.selenide.WebDriverRunner;
import com.wikantik.its.WithIntegrationTestSetup;
import com.wikantik.its.environment.Env;
import com.wikantik.pages.spa.ViewWikiPage;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.Cookie;
import org.openqa.selenium.support.ui.WebDriverWait;

import java.time.Duration;
import java.time.Instant;

import static com.codeborne.selenide.Selenide.$;

/**
 * End-to-end test of the OIDC SSO flow against a disposable
 * <a href="https://www.keycloak.org/">Keycloak</a>
 * container (started by docker-maven-plugin during pre-integration-test).
 *
 * <p>The test drives the full happy path:
 * <ol>
 *   <li>Browser opens {@code /sso/login} on the wiki.</li>
 *   <li>{@code SSORedirectServlet} 302s to Keycloak's authorize endpoint.</li>
 *   <li>Keycloak shows its login form; the test fills in username + password.</li>
 *   <li>Keycloak 302s to {@code /sso/callback?code=…&state=…}.</li>
 *   <li>{@code SSOCallbackServlet} + Spring Security exchange the code for an ID token
 *       (calls {@code /default/token}, {@code /default/jwks}).</li>
 *   <li>Browser lands on the wiki root; {@code SSOLoginModule} provisions the
 *       user via the {@code preferred_username} claim and establishes the wiki session.</li>
 * </ol>
 *
 * <p>Runs only under the {@code sso-it} Maven profile (see the module's
 * parent pom) so that routine CI doesn't need a docker daemon.
 */
public class SSOLoginIT extends WithIntegrationTestSetup {

    /**
     * Keycloak username (mapped to the {@code preferred_username} claim) that
     * becomes the provisioned wiki login name.
     */
    private static final String SSO_SUBJECT = "oidc-testuser";

    /**
     * Issuer URL of the Keycloak realm, injected by failsafe (see pom.xml). Stays
     * in sync with the port the docker-maven-plugin binds.
     */
    private static final String IDP_ISSUER =
        System.getProperty( "it-wikantik.oidc.issuer", "http://localhost:8088/realms/wikantik-it" );

    @Test
    void oidcLoginAutoProvisionsAndAuthenticates() {
        // Prime the Main page so the post-SSO redirect has a known landing
        // point and we can assert on the React UserBadge state.
        final ViewWikiPage main = ViewWikiPage.open( "Main" );
        Assertions.assertEquals(
            "G\u2019day (anonymous guest)", main.authenticatedText(),
            "Baseline: test starts with an anonymous session." );

        // Kick off the SSO flow. wikantik redirects to Keycloak.
        Selenide.open( baseUrl() + "/sso/login" );
        new WebDriverWait( WebDriverRunner.getWebDriver(), Duration.ofSeconds( 10 ) )
            .until( driver -> driver.getCurrentUrl().startsWith( IDP_ISSUER ) );
        System.out.println( "[SSO-IT] authorize URL: " + WebDriverRunner.getWebDriver().getCurrentUrl() );

        // Authenticate against Keycloak.
        new KeycloakLoginPage().submit( SSO_SUBJECT, "testpass" );

        // Capture the first URL we see once the browser leaves the IdP,
        // before it follows any further redirects.
        new WebDriverWait( WebDriverRunner.getWebDriver(), Duration.ofSeconds( 15 ) )
            .until( driver -> driver.getCurrentUrl().startsWith( baseUrl() ) );
        System.out.println( "[SSO-IT] first-wiki URL after IdP: " + WebDriverRunner.getWebDriver().getCurrentUrl() );

        new WebDriverWait( WebDriverRunner.getWebDriver(), Duration.ofSeconds( 15 ) )
            .until( driver -> driver.getCurrentUrl().startsWith( baseUrl() )
                          && !driver.getCurrentUrl().contains( "/sso/" ) );
        System.out.println( "[SSO-IT] post-callback URL: " + WebDriverRunner.getWebDriver().getCurrentUrl() );

        // Reload onto the Main page so the UserBadge reflects the now-active
        // session (the root redirect lands on an SPA route that we don't
        // otherwise assert against).
        final ViewWikiPage authedMain = ViewWikiPage.open( "Main" );
        $( "[data-testid=user-badge][data-authenticated=true]" )
            .shouldBe( Condition.visible, Duration.ofSeconds( 10 ) );

        Assertions.assertEquals(
            "G\u2019day, " + SSO_SUBJECT + " (authenticated)",
            authedMain.authenticatedText(),
            "After SSO, UserBadge should greet the preferred_username value." );

        // And logout should drop us back to an anonymous session — proving
        // that the SSO-provisioned session uses the same session tear-down
        // path as password logins.
        authedMain.clickOnLogout();
        Assertions.assertEquals(
            "G\u2019day (anonymous guest)", authedMain.authenticatedText(),
            "Logout should clear the SSO-provisioned session." );
    }

    /**
     * A single sign-on login gets a fixed 12-hour remember-me cookie ({@code wikantik.cookieAuthentication=true} in
     * this module's custom properties, {@code ssoExpiryHours} left at its default). The callback holds its
     * redirect until the cookie is on the response, so the browser must have it once the callback has finished.
     */
    @Test
    void ssoSignInSetsRememberMeCookie() {
        ViewWikiPage.open( "Main" );
        WebDriverRunner.getWebDriver().manage().deleteCookieNamed( "WikantikUID" );

        Selenide.open( baseUrl() + "/sso/login" );
        // Keycloak may still hold a session from another test in this class, in which case it answers
        // without showing its form.
        new WebDriverWait( WebDriverRunner.getWebDriver(), Duration.ofSeconds( 10 ) )
            .until( driver -> driver.getCurrentUrl().startsWith( IDP_ISSUER )
                          || ( driver.getCurrentUrl().startsWith( baseUrl() ) && !driver.getCurrentUrl().contains( "/sso/" ) ) );
        if( WebDriverRunner.getWebDriver().getCurrentUrl().startsWith( IDP_ISSUER ) ) {
            new KeycloakLoginPage().submit( SSO_SUBJECT, "testpass" );
        }
        new WebDriverWait( WebDriverRunner.getWebDriver(), Duration.ofSeconds( 15 ) )
            .until( driver -> driver.getCurrentUrl().startsWith( baseUrl() )
                          && !driver.getCurrentUrl().contains( "/sso/" ) );

        final Cookie cookie =
            WebDriverRunner.getWebDriver().manage().getCookieNamed( "WikantikUID" );
        Assertions.assertNotNull( cookie, "SSO sign-in should set the WikantikUID remember-me cookie." );
        Assertions.assertNotNull( cookie.getExpiry(), "The remember-me cookie must carry an expiry, not be a session cookie." );
        final long minutesLeft = Duration.between( Instant.now(), cookie.getExpiry().toInstant() ).toMinutes();
        Assertions.assertTrue( minutesLeft >= 11 * 60 + 30 && minutesLeft <= 12 * 60 + 30,
            "Expected about 12 hours of life, got " + minutesLeft + " minutes." );

        // The cookie alone signs the user in: with the session gone (a restart, or the other container),
        // RememberMeAuthFilter re-authenticates the SPA's /api calls from WikantikUID.
        WebDriverRunner.getWebDriver().manage().deleteCookieNamed( "JSESSIONID" );
        Assertions.assertNull( WebDriverRunner.getWebDriver().manage().getCookieNamed( "JSESSIONID" ),
            "precondition: the browser holds no session cookie" );
        Selenide.refresh();
        $( "[data-testid=user-badge][data-authenticated=true]" )
            .shouldBe( Condition.visible, Duration.ofSeconds( 15 ) );

        // Leave no signed-in browser behind for whichever test runs next.
        $( "[data-testid=user-badge-logout]" ).shouldBe( Condition.visible, Duration.ofSeconds( 10 ) ).click();
        // The session was restored by the cookie, yet the broker does not ask "Do you want to log out?" (V107): the browser
        // comes back by itself. The badge changes before it leaves, so the address is what tells.
        new WebDriverWait( WebDriverRunner.getWebDriver(), Duration.ofSeconds( 10 ) )
            .until( driver -> driver.getCurrentUrl().equals( baseUrl() + "/" ) );
        $( "[data-testid=user-badge][data-authenticated=false]" )
            .shouldBe( Condition.visible, Duration.ofSeconds( 10 ) );
    }

    /**
     * Signing in from a page lands the user back on that page, not on the front page: the SSO button
     * carries {@code ?return=}, {@code /sso/login} remembers it and {@code /sso/callback} redirects there.
     * The page need not exist; the SPA route is what the user was looking at.
     */
    @Test
    void ssoLoginReturnsToThePageItStartedFrom() {
        final String target = baseUrl() + "/wiki/SsoReturnTarget";
        Selenide.open( target );
        $( "[data-testid=user-badge-signin]" ).shouldBe( Condition.visible, Duration.ofSeconds( 15 ) ).click();
        $( "[data-testid=sso-login-button]" ).shouldBe( Condition.visible, Duration.ofSeconds( 10 ) ).click();

        // Keycloak may still hold a session from another test in this class, in which case it answers
        // without showing its form.
        new WebDriverWait( WebDriverRunner.getWebDriver(), Duration.ofSeconds( 10 ) )
            .until( driver -> driver.getCurrentUrl().startsWith( IDP_ISSUER )
                          || ( driver.getCurrentUrl().startsWith( baseUrl() ) && !driver.getCurrentUrl().contains( "/sso/" ) ) );
        if( WebDriverRunner.getWebDriver().getCurrentUrl().startsWith( IDP_ISSUER ) ) {
            new KeycloakLoginPage().submit( SSO_SUBJECT, "testpass" );
        }

        new WebDriverWait( WebDriverRunner.getWebDriver(), Duration.ofSeconds( 15 ) )
            .until( driver -> driver.getCurrentUrl().startsWith( baseUrl() )
                          && !driver.getCurrentUrl().contains( "/sso/" ) );
        Assertions.assertEquals( target, WebDriverRunner.getWebDriver().getCurrentUrl(),
            "After SSO the user should be back on the page they signed in from." );
        $( "[data-testid=user-badge][data-authenticated=true]" )
            .shouldBe( Condition.visible, Duration.ofSeconds( 10 ) );

        $( "[data-testid=user-badge-logout]" ).click();
        $( "[data-testid=user-badge][data-authenticated=false]" )
            .shouldBe( Condition.visible, Duration.ofSeconds( 10 ) );
    }

    /** Every test starts signed out at the provider; signing out of the wiki ends the broker's session, not this one. */
    @BeforeEach
    void signedOutAtTheProvider() {
        KeycloakLoginPage.signOut( IDP_ISSUER );
    }

    /**
     * The way out of a refused sign-in is one click, to the provider's account chooser. Only a real browser shows this:
     * it obeys the {@code Clear-Site-Data} header of the sign-out answer, which wipes this wiki's storage. The header
     * must leave cookies alone: a browser clears them for the whole registrable domain, so for every product on it.
     */
    @Test
    void aRefusedReaderGetsToTheAccountChooserWithOneClick() {
        for( final String button : new String[] { "sso-other-account", "sso-login-button" } ) {
            Selenide.open( baseUrl() + "/sso/login" );
            new WebDriverWait( WebDriverRunner.getWebDriver(), Duration.ofSeconds( 10 ) )
                .until( driver -> driver.getCurrentUrl().startsWith( IDP_ISSUER ) );
            // A password account of this name exists, so the wiki refuses the person the provider signs in.
            new KeycloakLoginPage().submit( Env.LOGIN_JANNE_USERNAME, "testpass" );
            $( "[data-testid=sso-error]" ).shouldBe( Condition.visible, Duration.ofSeconds( 15 ) );

            // Keycloak stands in for Google, but knows no account chooser: with a session it would answer at once.
            KeycloakLoginPage.signOut( IDP_ISSUER );
            Selenide.open( baseUrl() + "/login?error=sso_account_exists" );
            WebDriverRunner.getWebDriver().manage().addCookie( new Cookie( "neighbour", "stays", "/" ) );
            $( "[data-testid=" + button + "]" ).shouldBe( Condition.visible, Duration.ofSeconds( 10 ) ).click();

            new WebDriverWait( WebDriverRunner.getWebDriver(), Duration.ofSeconds( 15 ) )
                .withMessage( button + " leads to the provider with the wish for an account chooser" )
                .until( driver -> driver.getCurrentUrl().startsWith( IDP_ISSUER )
                              && driver.getCurrentUrl().contains( "prompt=select_account" ) );
            Assertions.assertNotNull( WebDriverRunner.getWebDriver().manage().getCookieNamed( "neighbour" ),
                "signing out of the wiki leaves the cookies of other products alone" );
        }
    }

    /**
     * Direct hit on the callback servlet with no {@code code} parameter must
     * fail gracefully — not with a 500 — and redirect back to the login page
     * with an error marker. Guards against regressions in the servlet's
     * catch-all error branch.
     */
    @Test
    void callbackWithoutCodeRedirectsToLoginError() {
        Selenide.open( baseUrl() + "/sso/callback" );
        new WebDriverWait( WebDriverRunner.getWebDriver(), Duration.ofSeconds( 10 ) )
            .until( driver -> driver.getCurrentUrl().contains( "/login" )
                          || driver.getCurrentUrl().contains( "error=" ) );
    }

    private static String baseUrl() {
        // Env.TESTS_BASE_URL is populated from -Dit-wikantik.base.url, which
        // the failsafe config in this module's pom sets to the context URL.
        return Env.TESTS_BASE_URL;
    }
}
