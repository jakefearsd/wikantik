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
package com.wikantik.war;

import com.wikantik.TestEngine;
import com.wikantik.api.core.Session;
import com.wikantik.api.spi.Wiki;
import com.wikantik.auth.UserManager;
import com.wikantik.auth.Users;
import com.wikantik.auth.apikeys.ApiKeyPrincipalRequest;
import com.wikantik.auth.apikeys.ApiKeyService;
import com.wikantik.auth.apikeys.ApiKeyServiceHolder;
import com.wikantik.auth.login.CookieAuthenticationLoginModule;
import com.wikantik.auth.login.LoginTokens;
import com.wikantik.auth.user.UserDatabase;
import com.wikantik.auth.user.UserProfile;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import javax.sql.DataSource;

import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Sends requests through every filter as the application registers them, in the application's own Tomcat, and compares
 * the answers with {@code filter-chain-record.txt}. The record was made before Spring Security took over sixteen of the
 * filters, so it says what must not change: who is refused where and with which body, who gets in as whom, what the
 * servlet behind the chain is told, and which headers leave in which order.
 *
 * <p>An intended change of a filter changes the record: run with {@code -Dfilter.chain.record=write}.</p>
 */
@RequiresPostgres
class FilterChainRecordTest {

    private static final Path RECORD = Path.of( "src", "test", "resources", "filter-chain-record.txt" );
    private static final String SCIM_TOKEN = "wikantik.scim.token";
    private static final String PASSWORD = "Filter-Chain-9x!";

    /** The paths of bin/surface-compare.py, with one more of each kind that a filter tells apart. */
    private static final List< String > PATHS = List.of( ( "/ /index.html /wiki/Main /wiki/Main?format=md /wiki/Main?format=json "
            + "/wiki/NoSuchPage /edit/Main /diff/Main /search /graph /page-graph /login /preferences /me/mentions /reset-password "
            + "/change-password /admin /admin/ /admin/users /admin/audit /admin/apikeys/a.b /admin/x.html /administrator /api /api/ "
            + "/apix /api/pages/Main /api/pages/NoSuch /api/pages /api/search?q=wiki /api/search /api/health /api/health/ready "
            + "/api/health/drain /api/capabilities /api/auth/user /api/auth/logout /api/auth/logout/x /api/nosuch /nosuch /nosuch.js "
            + "/robots.txt /ads.txt /favicon.svg /build-version.txt /sitemap.xml /news-sitemap.xml /feed.xml /atom.xml "
            + "/error/Forbidden.html /WEB-INF/web.xml /META-INF/MANIFEST.MF /assets /assets/ /images /images/ /favicons /export/Main "
            + "/id/abc /sparql /knowledge-mcp /wikantik-admin-mcp /tools/openapi.json /tools/search /scim/v2/Users /scim/v2 /scim "
            + "/attach/Main/x.png /api/attachments/Main /api/attachments /sso/login /sso/callback /sso/backchannel /api/spring "
            + "/wiki/ /wiki /wiki/Main;jsessionid=1 /wiki/%2e%2e/x /wiki/a%2Fb /wiki/a%5Cb /wiki/%zz /wiki/%00 /wiki/<x> "
            + "/wiki/Main?a=[1] /api/pages/Caf%C3%A9 /api/bundle?q=wiki //admin/users /admin//users /./admin/users /x/../admin/users "
            + "/%61dmin/users /admin%2Fusers /admin;x=1/users /admin/users;x=1 /ADMIN/users /admin/%2e%2e/api/pages /api/%2E/pages "
            + "/api/pages/a%0d%0ab /api/pages/%25 /api/pages/%2525 /api/pages/%e2%82 \\admin\\users /admin/users? /metrics" )
            .split( " " ) );

    /** One path of each kind of answer, sent with every method, by every caller, asking for a page and for data. */
    private static final List< String > CROSSED = List.of( "/", "/wiki/Main", "/api/pages/Main", "/api/auth/logout", "/api/attachments/Main",
            "/admin/users", "/admin/apikeys/a.b", "/scim/v2/Users", "/attach/Main/x.png", "/sso/callback", "/sso/backchannel", "/sparql",
            "/tools/search", "/knowledge-mcp", "/robots.txt" );

    private static TestEngine engine;
    private static BareContainer container;
    private static String policy;
    /** Who sends a request, and the header lines that say so. */
    private static final Map< String, List< String > > CALLERS = new LinkedHashMap<>();

    @BeforeAll
    static void start( @TempDir final Path base ) throws Exception {
        System.setProperty( SCIM_TOKEN, "scim-token" );
        engine = TestEngine.build( TestEngine.with( "wikantik.cookieAuthentication", "true" ) );
        PostgresTestDb.truncate( "api_keys", "login_token" );
        final DataSource database = PostgresTestDb.createDataSource();
        LoginTokens.wire( engine, engine.getWikiProperties(), database );
        final ApiKeyService keys = new ApiKeyService( database );
        ApiKeyServiceHolder.setForTesting( keys );
        container = BareContainer.withFilters( base, engine, new Echo() );

        policy = ContainerSurface.read( ContainerSurface.INVENTORY ).filter( "CSPFilter" ).initParams().get( "CSPValue" );

        user( "chainuser", false );
        user( "chainflagged", true );
        CALLERS.put( "nobody", List.of() );
        CALLERS.put( "admin by password", List.of( basic( Users.ADMIN, Users.ADMIN_PASS ) ) );
        CALLERS.put( "user by password", List.of( basic( "chainuser", PASSWORD ) ) );
        CALLERS.put( "user with a wrong password", List.of( basic( "chainuser", "wrong" ) ) );
        CALLERS.put( "broken Basic header", List.of( "Authorization: Basic %%%" ) );
        CALLERS.put( "Basic header without a name", List.of( basic( "", "x" ) ) );
        CALLERS.put( "admin's session", List.of( session( basic( Users.ADMIN, Users.ADMIN_PASS ) ) ) );
        CALLERS.put( "user's session", List.of( session( basic( "chainuser", PASSWORD ) ) ) );
        CALLERS.put( "session that must change its password", List.of( session( basic( "chainflagged", PASSWORD ) ) ) );
        CALLERS.put( "remembered user", List.of( remembered( "chainuser" ) ) );
        CALLERS.put( "key for agents", List.of( "Authorization: Bearer "
                + keys.generate( "chainuser", "agents", ApiKeyService.Scope.MCP_ADMIN, "test" ).plaintext() ) );
        CALLERS.put( "key for tools and a user's session", List.of( "Authorization: Bearer "
                + keys.generate( "chainuser", "tools", ApiKeyService.Scope.TOOLS, "test" ).plaintext(), CALLERS.get( "user's session" ).get( 0 ) ) );
        CALLERS.put( "key for agents and a remembered user", List.of( CALLERS.get( "key for agents" ).get( 0 ),
                CALLERS.get( "remembered user" ).get( 0 ) ) );
        CALLERS.put( "unknown key", List.of( "Authorization: Bearer nothing" ) );
        CALLERS.put( "identity provider's SCIM client", List.of( "Authorization: Bearer scim-token" ) );
    }

    @AfterAll
    static void stop() {
        System.clearProperty( SCIM_TOKEN );
        ApiKeyServiceHolder.setForTesting( null );
        if ( container != null ) {
            container.close();
        }
        if ( engine != null ) {
            engine.stop();
        }
    }

    @Test
    void theAnswersAreThoseOnRecord() throws Exception {
        final Map< String, Map< String, List< String > > > answers = new TreeMap<>();
        for ( final String path : PATHS ) {
            for ( final String caller : List.of( "nobody", "admin by password" ) ) {
                record( answers, "GET", path, caller, List.of() );
            }
        }
        for ( final String path : CROSSED ) {
            for ( final String method : List.of( "GET", "HEAD", "POST", "PUT", "DELETE", "PATCH", "OPTIONS", "TRACE", "get", "MADEUP" ) ) {
                for ( final String caller : CALLERS.keySet() ) {
                    record( answers, method, path, caller, List.of( "Accept: application/json" ) );
                }
                record( answers, method, path, "nobody", List.of( "Accept: text/html" ) );
                record( answers, method, path, "user's session", List.of( "Accept: text/html" ) );
                record( answers, method, path, "user's session", List.of( "Origin: https://elsewhere.example" ) );
                record( answers, method, path, "nobody", List.of( "X-Forwarded-Proto: https", "X-Forwarded-For: 203.0.113.9" ) );
            }
        }
        final StringBuilder record = new StringBuilder();
        answers.forEach( ( answer, requests ) -> {
            record.append( "====\n" ).append( answer ).append( "---- to\n" );
            requests.forEach( ( request, methods ) -> record.append( request ).append( ": " ).append( String.join( " ", methods ) ).append( '\n' ) );
        } );
        final boolean write = "write".equals( System.getProperty( "filter.chain.record" ) );
        final Path here = write ? RECORD : Path.of( "target", RECORD.getFileName().toString() );
        Files.writeString( here, record );
        assertEquals( Files.readString( RECORD ), record.toString(), () -> "Compare " + RECORD + " with " + here );
    }

    /** Whoever the wiki takes the caller for, Spring takes them for the same, on every path and without a session for the answer. */
    @Test
    void springKnowsWhoTheWikiKnows() throws Exception {
        final String admin = "admin [GROUP_Admin, ROLE_All, ROLE_Authenticated]";
        final String user = "chainuser [ROLE_All, ROLE_Authenticated]";
        for ( final String path : List.of( "/api/pages/Main", "/api/attachments/Main", "/admin/users" ) ) {
            assertEquals( admin, spring( path, "admin by password" ) );
            assertEquals( admin + " in a session", spring( path, "admin's session" ) );
        }
        assertEquals( user, spring( "/api/pages/Main", "user by password" ) );
        assertEquals( user + " in a session", spring( "/api/pages/Main", "remembered user" ) );
        for ( final String path : List.of( "/api/pages/Main", "/id/abc", "/sso/login", "/export/Main" ) ) {
            assertEquals( user + " in a session", spring( path, "user's session" ), path );
            assertEquals( "nobody", spring( path, "nobody" ), path );
        }
        assertEquals( user + " in a session", spring( "/attach/Main/x.png", "user's session" ) );
        // Not the owner of the key, nor the reader whose cookie came with it: neither has signed in.
        assertEquals( "nobody", spring( "/api/attachments/Main", "key for agents" ) );
        assertEquals( "nobody", spring( "/api/attachments/Main", "key for agents and a remembered user" ) );
        assertEquals( "nobody", spring( "/scim/v2/Users", "identity provider's SCIM client" ) );
    }

    private static String spring( final String path, final String caller ) throws IOException {
        final String answer = send( "GET", path + "?spring", CALLERS.get( caller ) );
        assertTrue( answer.startsWith( "HTTP/1.1 200" ), answer );
        return answer.substring( answer.indexOf( "\r\n\r\n" ) + 4 );
    }

    /** The record shows something only if the callers are who they claim to be and most requests get through. */
    @Test
    void theRecordHasEveryKindOfAnswer() throws Exception {
        final String record = Files.readString( RECORD );
        for ( final String expected : List.of( "signed in as admin", "signed in as chainuser", "with a key", "HTTP/1.1 401", "HTTP/1.1 403",
                "HTTP/1.1 400", "HTTP/1.1 302", "PASSWORD_CHANGE_REQUIRED", "Invalid API key", "invalid or missing bearer token",
                "Cross-origin request refused", "async refused" ) ) {
            assertTrue( record.contains( expected ), expected );
        }
    }

    private static void record( final Map< String, Map< String, List< String > > > answers, final String method, final String path,
                                final String caller, final List< String > headers ) throws IOException {
        final List< String > lines = new ArrayList<>( CALLERS.get( caller ) );
        lines.addAll( headers );
        answers.computeIfAbsent( readable( send( method, path, lines ) ), a -> new LinkedHashMap<>() )
                .computeIfAbsent( path + " by " + caller + ( headers.isEmpty() ? "" : " with " + String.join( ", ", headers ) ),
                        r -> new ArrayList<>() ).add( method );
    }

    /** A plain socket: a client library would refuse to send some of these. */
    private static String send( final String method, final String path, final List< String > headers ) throws IOException {
        try ( Socket socket = new Socket( "127.0.0.1", container.port() ) ) {
            socket.setSoTimeout( 20_000 );
            final StringBuilder request = new StringBuilder( method ).append( ' ' ).append( path )
                    .append( " HTTP/1.1\r\nHost: wiki.example\r\nConnection: close\r\nContent-Length: 0\r\n" );
            headers.forEach( h -> request.append( h ).append( "\r\n" ) );
            socket.getOutputStream().write( request.append( "\r\n" ).toString().getBytes( StandardCharsets.ISO_8859_1 ) );
            return new String( socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8 );
        }
    }

    /** Without what differs from run to run. */
    private static String readable( final String answer ) {
        return answer.replace( "\r\n", "\n" )
                .replace( policy, "<the inventory's>" )
                .replaceAll( "(?s)(\nETag: ).*(\nContent-Type: [^\n]*\n).*", "$1<a file>$2" )
                .replaceAll( "(?m)^(Date|X-Request-Id|X-Correlation-Id): .*\n", "" )
                .replaceAll( "JSESSIONID=[0-9A-F]+", "JSESSIONID=*" )
                .replaceAll( "(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", "<id>" )
                .replaceAll( "(?s)<!doctype html>.*</html>", "<a page>" )
                .strip() + "\n";
    }

    private static void user( final String login, final boolean mustChangePassword ) throws Exception {
        final UserDatabase users = engine.getManager( UserManager.class ).getUserDatabase();
        final UserProfile profile = users.newProfile();
        profile.setLoginName( login );
        profile.setFullname( "Reader " + login );
        profile.setEmail( login + "@example.org" );
        profile.setPassword( PASSWORD );
        profile.setPasswordMustChange( mustChangePassword );
        users.save( profile );
    }

    private static String basic( final String user, final String password ) {
        return "Authorization: Basic " + Base64.getEncoder().encodeToString( ( user + ":" + password ).getBytes( StandardCharsets.UTF_8 ) );
    }

    /** A sign-in that names a session, though one that is gone, gets a new one. */
    private static String session( final String credentials ) throws IOException {
        final String answer = send( "GET", "/api/auth/user", List.of( credentials, "Cookie: JSESSIONID=GONE" ) );
        final Matcher cookie = Pattern.compile( "Set-Cookie: (JSESSIONID=[0-9A-F]+)" ).matcher( answer );
        assertTrue( cookie.find(), answer );
        return "Cookie: " + cookie.group( 1 );
    }

    private static String remembered( final String login ) {
        final HttpServletResponse response = Mockito.mock( HttpServletResponse.class );
        CookieAuthenticationLoginModule.setLoginCookie( engine, response, login );
        final ArgumentCaptor< Cookie > cookie = ArgumentCaptor.forClass( Cookie.class );
        Mockito.verify( response ).addCookie( cookie.capture() );
        return "Cookie: " + cookie.getValue().getName() + "=" + cookie.getValue().getValue();
    }

    /** Behind the filters: tells what of the request arrived, and as whom. */
    private static final class Echo extends HttpServlet {
        private static final long serialVersionUID = 1L;

        @Override
        protected void service( final HttpServletRequest request, final HttpServletResponse response ) throws IOException {
            if ( "spring".equals( request.getQueryString() ) ) {
                final Authentication known = SecurityContextHolder.getContext().getAuthentication();
                response.getWriter().print( ( known == null ? "nobody" : known.getName() + " " + known.getAuthorities() )
                        + ( request.getSession( false ) == null ? "" : " in a session" ) );
                return;
            }
            final boolean hasSession = request.getSession( false ) != null;
            final Session session = Wiki.session().find( engine, request );
            response.setContentType( "text/plain" );
            response.getWriter().print( "servlet " + request.getServletPath() + " " + request.getPathInfo()
                    + ( session.isAuthenticated() ? ", signed in as " + session.getLoginPrincipal().getName() : "" )
                    + ( hasSession ? ", in a session" : "" )
                    + ( request.getAttribute( ApiKeyPrincipalRequest.ATTR_API_KEY_RECORD ) != null ? ", with a key" : "" )
                    + ( request.getUserPrincipal() != null ? ", principal " + request.getUserPrincipal().getName() : "" )
                    + ( request.isAsyncSupported() ? "" : ", async refused" )
                    + ( request instanceof HttpServletRequestWrapper ? ", wrapped as " + request.getClass().getSimpleName() : "" ) );
        }
    }
}
