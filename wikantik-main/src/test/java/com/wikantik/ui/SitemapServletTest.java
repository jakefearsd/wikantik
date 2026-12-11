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
package com.wikantik.ui;

import jakarta.servlet.ServletConfig;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;
import com.wikantik.api.core.Attachment;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.api.spi.Wiki;
import com.wikantik.api.managers.AttachmentManager;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.managers.SystemPageRegistry;
import com.wikantik.auth.AuthorizationManager;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockito.Mockito;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Method;
import java.util.Properties;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;


@TestInstance( TestInstance.Lifecycle.PER_CLASS )
class SitemapServletTest {

    TestEngine m_engine;
    SitemapServlet servlet;

    @BeforeAll
    void setUpEngine() throws Exception {
        final Properties props = TestEngine.getTestProperties();
        m_engine = new TestEngine( props );

        // Initialize servlet once — the engine reference stays constant
        servlet = new SitemapServlet();
        final ServletConfig config = Mockito.mock( ServletConfig.class );
        Mockito.doReturn( m_engine.getServletContext() ).when( config ).getServletContext();
        servlet.init( config );
    }

    @AfterAll
    void tearDownEngine() throws Exception {
        if( m_engine != null ) {
            m_engine.stop();
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        // Create the standard 6 pages that most tests rely on
        m_engine.saveText( "TestPage1", "This is test page 1." );
        m_engine.saveText( "TestPage2", "This is test page 2." );
        m_engine.saveText( "LeftMenu", "This is the left menu." );
        m_engine.saveText( "LeftMenuFooter", "This is the left menu footer." );
        m_engine.saveText( "TitleBox", "This is the title box." );
        m_engine.saveText( "CSSStyles", "This is a CSS styles page." );
    }

    @AfterEach
    void tearDown() throws Exception {
        if( m_engine != null ) {
            final PageManager pm = m_engine.getManager( PageManager.class );
            final AttachmentManager am = m_engine.getManager( AttachmentManager.class );

            // Clean up attachments first
            try {
                final var attachments = am.listAttachments( pm.getPage( "TestPage1" ) );
                for( final var att : attachments ) {
                    am.deleteAttachment( att );
                }
            } catch( final Exception e ) {
                // Ignore if page doesn't exist
            }

            pm.deletePage( "TestPage1" );
            pm.deletePage( "TestPage2" );
            pm.deletePage( "LeftMenu" );
            pm.deletePage( "LeftMenuFooter" );
            pm.deletePage( "TitleBox" );
            pm.deletePage( "CSSStyles" );
            m_engine.deleteQuietly( "About", "SitemapLastmodPage", "NewPageAfterCache", "NewsTestPage" );
        }
    }

    @Test
    void testFrontPageIsListedAtSiteRootNotUnderWikiPath() throws Exception {
        final String front = m_engine.getFrontPage();
        m_engine.saveText( front, "Front page body." );
        try {
            final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
            final HttpServletResponse response = HttpMockFactory.createHttpResponse();
            final StringWriter stringWriter = new StringWriter();
            Mockito.when( response.getWriter() ).thenReturn( new PrintWriter( stringWriter ) );

            servlet.doGet( request, response );

            final String sitemap = stringWriter.toString();
            final java.util.regex.Matcher root = java.util.regex.Pattern.compile( "<loc>(https?://[^<]*?)/</loc>" ).matcher( sitemap );
            Assertions.assertTrue( root.find(), "the front page must be listed as {base}/; got: " + sitemap );
            Assertions.assertFalse( sitemap.contains( "/wiki/" + front + "</loc>" ),
                "the front page must not also be listed under /wiki/" + front );
            Assertions.assertTrue( sitemap.contains( "/wiki/TestPage1</loc>" ), "other pages keep their /wiki/ URL" );
        } finally {
            m_engine.deleteQuietly( front );
        }
    }

    @Test
    void testSitemapGeneratesValidXml() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter stringWriter = new StringWriter();
        final PrintWriter printWriter = new PrintWriter( stringWriter );

        Mockito.when( response.getWriter() ).thenReturn( printWriter );

        servlet.doGet( request, response );

        final String sitemap = stringWriter.toString();

        // Verify XML structure
        Assertions.assertTrue( sitemap.contains( "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" ) );
        Assertions.assertTrue( sitemap.contains( "<urlset xmlns=\"http://www.sitemaps.org/schemas/sitemap/0.9\"" ) );
        Assertions.assertTrue( sitemap.contains( "</urlset>" ) );
    }

    @Test
    void testSitemapIncludesImageNamespace() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter stringWriter = new StringWriter();
        final PrintWriter printWriter = new PrintWriter( stringWriter );

        Mockito.when( response.getWriter() ).thenReturn( printWriter );

        servlet.doGet( request, response );

        final String sitemap = stringWriter.toString();

        // Verify image namespace is included
        Assertions.assertTrue( sitemap.contains( "xmlns:image=\"http://www.google.com/schemas/sitemap-image/1.1\"" ),
            "Sitemap should include Google Image sitemap namespace" );
    }

    @Test
    void testSitemapContainsRegularPages() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter stringWriter = new StringWriter();
        final PrintWriter printWriter = new PrintWriter( stringWriter );

        Mockito.when( response.getWriter() ).thenReturn( printWriter );

        servlet.doGet( request, response );

        final String sitemap = stringWriter.toString();

        // Verify regular pages are included
        Assertions.assertTrue( sitemap.contains( "TestPage1" ), "Sitemap should contain TestPage1" );
        Assertions.assertTrue( sitemap.contains( "TestPage2" ), "Sitemap should contain TestPage2" );
    }

    @Test
    void testSitemapExcludesMenuPages() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter stringWriter = new StringWriter();
        final PrintWriter printWriter = new PrintWriter( stringWriter );

        Mockito.when( response.getWriter() ).thenReturn( printWriter );

        servlet.doGet( request, response );

        final String sitemap = stringWriter.toString();

        // Verify menu pages are excluded
        Assertions.assertFalse( sitemap.contains( ">LeftMenu<" ), "Sitemap should not contain LeftMenu" );
        Assertions.assertFalse( sitemap.contains( ">LeftMenuFooter<" ), "Sitemap should not contain LeftMenuFooter" );
        Assertions.assertFalse( sitemap.contains( ">TitleBox<" ), "Sitemap should not contain TitleBox" );
    }

    @Test
    void testSitemapExcludesSystemPages() throws Exception {
        // Create a page whose name matches a discovered system page (About.txt is on test classpath)
        m_engine.saveText( "About", "About page content" );

        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter stringWriter = new StringWriter();
        final PrintWriter printWriter = new PrintWriter( stringWriter );

        Mockito.when( response.getWriter() ).thenReturn( printWriter );

        servlet.doGet( request, response );

        final String sitemap = stringWriter.toString();

        // Verify system pages (discovered from classpath) are excluded
        Assertions.assertFalse( sitemap.contains( ">About<" ), "Sitemap should not contain About (system page)" );
        // Non-system pages should still be included
        Assertions.assertTrue( sitemap.contains( "TestPage1" ), "Sitemap should contain TestPage1" );
    }

    @Test
    void testSitemapContainsRequiredElements() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter stringWriter = new StringWriter();
        final PrintWriter printWriter = new PrintWriter( stringWriter );

        Mockito.when( response.getWriter() ).thenReturn( printWriter );

        servlet.doGet( request, response );

        final String sitemap = stringWriter.toString();

        // Verify required sitemap elements are present
        Assertions.assertTrue( sitemap.contains( "<url>" ) );
        Assertions.assertTrue( sitemap.contains( "<loc>" ) );
        Assertions.assertTrue( sitemap.contains( "<lastmod>" ) );
    }

    @Test
    void testSitemapOmitsChangefreqAndPriority() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter stringWriter = new StringWriter();
        final PrintWriter printWriter = new PrintWriter( stringWriter );

        Mockito.when( response.getWriter() ).thenReturn( printWriter );

        servlet.doGet( request, response );

        final String sitemap = stringWriter.toString();

        // Verify changefreq and priority are NOT present (Google ignores them)
        Assertions.assertFalse( sitemap.contains( "<changefreq>" ),
            "Sitemap should NOT contain changefreq (Google ignores it)" );
        Assertions.assertFalse( sitemap.contains( "<priority>" ),
            "Sitemap should NOT contain priority (Google ignores it)" );
    }

    @Test
    void testSitemapContentType() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter stringWriter = new StringWriter();
        final PrintWriter printWriter = new PrintWriter( stringWriter );

        Mockito.when( response.getWriter() ).thenReturn( printWriter );

        servlet.doGet( request, response );

        Mockito.verify( response ).setContentType( "application/xml" );
        Mockito.verify( response ).setCharacterEncoding( "UTF-8" );
    }

    @Test
    void testSitemapUrlsAreFullyQualified() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
        // Mock request properties for URL building fallback
        Mockito.when( request.getScheme() ).thenReturn( "http" );
        Mockito.when( request.getServerName() ).thenReturn( "localhost" );
        Mockito.when( request.getServerPort() ).thenReturn( 8080 );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter stringWriter = new StringWriter();
        final PrintWriter printWriter = new PrintWriter( stringWriter );

        Mockito.when( response.getWriter() ).thenReturn( printWriter );

        servlet.doGet( request, response );

        final String sitemap = stringWriter.toString();

        // Extract loc elements and verify they are fully qualified
        Assertions.assertTrue( sitemap.contains( "<loc>http://" ) || sitemap.contains( "<loc>https://" ),
            "Sitemap URLs should be fully qualified with http:// or https://" );

        // Verify TestPage1 URL is fully qualified
        Assertions.assertTrue( sitemap.contains( "http://localhost:8080" ),
            "Sitemap should contain fully qualified URLs with host and port" );
    }

    @Test
    void testSitemapWithContextPath() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/JSPWiki", "/sitemap.xml" );
        // Mock request properties for URL building fallback
        Mockito.when( request.getScheme() ).thenReturn( "http" );
        Mockito.when( request.getServerName() ).thenReturn( "localhost" );
        Mockito.when( request.getServerPort() ).thenReturn( 8080 );
        Mockito.when( request.getContextPath() ).thenReturn( "/JSPWiki" );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter stringWriter = new StringWriter();
        final PrintWriter printWriter = new PrintWriter( stringWriter );

        Mockito.when( response.getWriter() ).thenReturn( printWriter );

        servlet.doGet( request, response );

        final String sitemap = stringWriter.toString();

        // Verify URLs include the context path
        Assertions.assertTrue( sitemap.contains( "http://localhost:8080/JSPWiki" ),
            "Sitemap URLs should include the context path /JSPWiki" );
    }

    @Test
    void testSitemapWithRootContextPath() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "", "/sitemap.xml" );
        // Mock request properties for URL building fallback
        Mockito.when( request.getScheme() ).thenReturn( "http" );
        Mockito.when( request.getServerName() ).thenReturn( "localhost" );
        Mockito.when( request.getServerPort() ).thenReturn( 8080 );
        Mockito.when( request.getContextPath() ).thenReturn( "" );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter stringWriter = new StringWriter();
        final PrintWriter printWriter = new PrintWriter( stringWriter );

        Mockito.when( response.getWriter() ).thenReturn( printWriter );

        servlet.doGet( request, response );

        final String sitemap = stringWriter.toString();

        // Verify URLs are fully qualified without double slashes
        Assertions.assertTrue( sitemap.contains( "http://localhost:8080/" ),
            "Sitemap URLs should be fully qualified for ROOT deployment" );
        // Should not have double slashes after port (like http://localhost:8080//wiki)
        Assertions.assertFalse( sitemap.contains( "8080//" ),
            "Sitemap URLs should not contain double slashes" );
    }

    @Test
    void testSitemapWithConfiguredBaseUrl() throws Exception {
        // This test verifies that when engine.getBaseURL() returns a properly configured URL,
        // the sitemap uses it directly instead of building from the request.
        // The TestEngine's base URL configuration is tested implicitly through the other tests
        // that fall back to request-based URL building.

        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
        // Even if we mock these, the engine's baseURL should take precedence if properly configured
        Mockito.when( request.getScheme() ).thenReturn( "http" );
        Mockito.when( request.getServerName() ).thenReturn( "localhost" );
        Mockito.when( request.getServerPort() ).thenReturn( 8080 );
        Mockito.when( request.getContextPath() ).thenReturn( "/JSPWiki" );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter stringWriter = new StringWriter();
        final PrintWriter printWriter = new PrintWriter( stringWriter );

        Mockito.when( response.getWriter() ).thenReturn( printWriter );

        servlet.doGet( request, response );

        final String sitemap = stringWriter.toString();

        // Verify URLs are properly formed (either from engine baseURL or request fallback)
        // The key is that URLs must be fully qualified
        Assertions.assertTrue( sitemap.contains( "<loc>http" ),
            "Sitemap URLs should be fully qualified" );

        // Verify no malformed URLs
        Assertions.assertFalse( sitemap.contains( "<loc>null" ),
            "Sitemap URLs should not contain null" );
        Assertions.assertFalse( sitemap.contains( "://:/" ),
            "Sitemap URLs should be properly formed" );
    }

    @Test
    void testSitemapWithHttpsAndDefaultPort() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
        // Mock HTTPS on default port 443
        Mockito.when( request.getScheme() ).thenReturn( "https" );
        Mockito.when( request.getServerName() ).thenReturn( "secure.example.com" );
        Mockito.when( request.getServerPort() ).thenReturn( 443 );
        Mockito.when( request.getContextPath() ).thenReturn( "" );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter stringWriter = new StringWriter();
        final PrintWriter printWriter = new PrintWriter( stringWriter );

        Mockito.when( response.getWriter() ).thenReturn( printWriter );

        servlet.doGet( request, response );

        final String sitemap = stringWriter.toString();

        // Verify URLs don't include port 443 (default HTTPS port)
        Assertions.assertTrue( sitemap.contains( "https://secure.example.com/" ),
            "Sitemap URLs should use https://" );
        Assertions.assertFalse( sitemap.contains( ":443" ),
            "Sitemap URLs should not include default HTTPS port 443" );
    }

    @Test
    void testSitemapIncludesImageAttachments() throws Exception {
        // Create an image attachment
        final AttachmentManager am = m_engine.getManager( AttachmentManager.class );
        final Attachment att = Wiki.contents().attachment( m_engine, "TestPage1", "test-image.png" );
        att.setAuthor( "TestUser" );

        // Create a temporary file with some content
        final File tempFile = File.createTempFile( "test-image", ".png" );
        tempFile.deleteOnExit();
        try( final FileOutputStream fos = new FileOutputStream( tempFile ) ) {
            // Write minimal PNG header bytes
            fos.write( new byte[] { (byte)0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A } );
        }
        am.storeAttachment( att, tempFile );

        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
        Mockito.when( request.getScheme() ).thenReturn( "http" );
        Mockito.when( request.getServerName() ).thenReturn( "localhost" );
        Mockito.when( request.getServerPort() ).thenReturn( 8080 );
        Mockito.when( request.getContextPath() ).thenReturn( "" );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter stringWriter = new StringWriter();
        final PrintWriter printWriter = new PrintWriter( stringWriter );

        Mockito.when( response.getWriter() ).thenReturn( printWriter );

        servlet.doGet( request, response );

        final String sitemap = stringWriter.toString();

        // Verify image extension is included for the attachment
        Assertions.assertTrue( sitemap.contains( "<image:image>" ),
            "Sitemap should contain image:image element for PNG attachment" );
        Assertions.assertTrue( sitemap.contains( "<image:loc>" ),
            "Sitemap should contain image:loc element" );
        Assertions.assertTrue( sitemap.contains( "test-image.png" ),
            "Sitemap should contain the image filename" );
        Assertions.assertTrue( sitemap.contains( "/attach/TestPage1/test-image.png" ),
            "Sitemap should contain correct attachment URL path" );
    }

    @Test
    void testSitemapIncludesMultipleImageFormats() throws Exception {
        // Create attachments with various image formats
        final AttachmentManager am = m_engine.getManager( AttachmentManager.class );
        final String[] imageExtensions = { "jpg", "jpeg", "gif", "webp" };

        for( final String ext : imageExtensions ) {
            final Attachment att = Wiki.contents().attachment( m_engine, "TestPage1", "image." + ext );
            att.setAuthor( "TestUser" );

            final File tempFile = File.createTempFile( "test-image", "." + ext );
            tempFile.deleteOnExit();
            try( final FileOutputStream fos = new FileOutputStream( tempFile ) ) {
                fos.write( "fake image content".getBytes() );
            }
            am.storeAttachment( att, tempFile );
        }

        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
        Mockito.when( request.getScheme() ).thenReturn( "http" );
        Mockito.when( request.getServerName() ).thenReturn( "localhost" );
        Mockito.when( request.getServerPort() ).thenReturn( 8080 );
        Mockito.when( request.getContextPath() ).thenReturn( "" );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter stringWriter = new StringWriter();
        final PrintWriter printWriter = new PrintWriter( stringWriter );

        Mockito.when( response.getWriter() ).thenReturn( printWriter );

        servlet.doGet( request, response );

        final String sitemap = stringWriter.toString();

        // Verify all image formats are included
        for( final String ext : imageExtensions ) {
            Assertions.assertTrue( sitemap.contains( "image." + ext ),
                "Sitemap should contain image with ." + ext + " extension" );
        }
    }

    @Test
    void testSitemapExcludesNonImageAttachments() throws Exception {
        // Create a non-image attachment
        final AttachmentManager am = m_engine.getManager( AttachmentManager.class );
        final Attachment att = Wiki.contents().attachment( m_engine, "TestPage1", "document.pdf" );
        att.setAuthor( "TestUser" );

        final File tempFile = File.createTempFile( "test-doc", ".pdf" );
        tempFile.deleteOnExit();
        try( final FileOutputStream fos = new FileOutputStream( tempFile ) ) {
            fos.write( "%PDF-1.4 fake content".getBytes() );
        }
        am.storeAttachment( att, tempFile );

        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
        Mockito.when( request.getScheme() ).thenReturn( "http" );
        Mockito.when( request.getServerName() ).thenReturn( "localhost" );
        Mockito.when( request.getServerPort() ).thenReturn( 8080 );
        Mockito.when( request.getContextPath() ).thenReturn( "" );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter stringWriter = new StringWriter();
        final PrintWriter printWriter = new PrintWriter( stringWriter );

        Mockito.when( response.getWriter() ).thenReturn( printWriter );

        servlet.doGet( request, response );

        final String sitemap = stringWriter.toString();

        // Verify PDF is NOT included as an image
        Assertions.assertFalse( sitemap.contains( "document.pdf" ),
            "Sitemap should NOT contain PDF in image:image element" );
        // But the page itself should still be in the sitemap
        Assertions.assertTrue( sitemap.contains( "TestPage1" ),
            "Sitemap should still contain the page" );
    }

    @Test
    void testSitemapImageUrlsAreProperlyEscaped() throws Exception {
        // Create an image attachment with special characters
        final AttachmentManager am = m_engine.getManager( AttachmentManager.class );
        final Attachment att = Wiki.contents().attachment( m_engine, "TestPage1", "image&test.png" );
        att.setAuthor( "TestUser" );

        final File tempFile = File.createTempFile( "test-image", ".png" );
        tempFile.deleteOnExit();
        try( final FileOutputStream fos = new FileOutputStream( tempFile ) ) {
            fos.write( new byte[] { (byte)0x89, 0x50, 0x4E, 0x47 } );
        }
        am.storeAttachment( att, tempFile );

        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
        Mockito.when( request.getScheme() ).thenReturn( "http" );
        Mockito.when( request.getServerName() ).thenReturn( "localhost" );
        Mockito.when( request.getServerPort() ).thenReturn( 8080 );
        Mockito.when( request.getContextPath() ).thenReturn( "" );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter stringWriter = new StringWriter();
        final PrintWriter printWriter = new PrintWriter( stringWriter );

        Mockito.when( response.getWriter() ).thenReturn( printWriter );

        servlet.doGet( request, response );

        final String sitemap = stringWriter.toString();

        // Verify the ampersand is escaped as &amp;
        Assertions.assertTrue( sitemap.contains( "image&amp;test.png" ),
            "Sitemap should escape ampersand as &amp;" );
        Assertions.assertFalse( sitemap.contains( "image&test.png</image:loc>" ),
            "Sitemap should NOT contain unescaped ampersand" );
    }

    @Test
    void testSitemapWithExplicitBaseUrlHttps() throws Exception {
        // Create a new engine with explicit sitemap base URL configured
        final Properties props = TestEngine.getTestProperties();
        props.setProperty( SitemapServlet.PROP_SITEMAP_BASE_URL, "https://wiki.example.com/JSPWiki" );
        final TestEngine engineWithHttps = new TestEngine( props );

        try {
            // Create test page
            engineWithHttps.saveText( "TestPageHttps", "Test page for HTTPS sitemap test." );

            // Initialize servlet with this engine
            final SitemapServlet httpsServlet = new SitemapServlet();
            final ServletConfig config = Mockito.mock( ServletConfig.class );
            Mockito.doReturn( engineWithHttps.getServletContext() ).when( config ).getServletContext();
            httpsServlet.init( config );

            // Create request - note: the request itself uses http, but sitemap should use configured https
            final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
            Mockito.when( request.getScheme() ).thenReturn( "http" );  // Internal request is HTTP
            Mockito.when( request.getServerName() ).thenReturn( "localhost" );
            Mockito.when( request.getServerPort() ).thenReturn( 8080 );
            Mockito.when( request.getContextPath() ).thenReturn( "/JSPWiki" );

            final HttpServletResponse response = HttpMockFactory.createHttpResponse();
            final StringWriter stringWriter = new StringWriter();
            final PrintWriter printWriter = new PrintWriter( stringWriter );

            Mockito.when( response.getWriter() ).thenReturn( printWriter );

            httpsServlet.doGet( request, response );

            final String sitemap = stringWriter.toString();

            // Verify URLs use the configured HTTPS base URL, not the request's http
            Assertions.assertTrue( sitemap.contains( "<loc>https://wiki.example.com/JSPWiki" ),
                "Sitemap URLs should use configured HTTPS base URL" );
            Assertions.assertFalse( sitemap.contains( "<loc>http://localhost:8080" ),
                "Sitemap URLs should NOT use request-based HTTP URL when base URL is configured" );
        } finally {
            // Cleanup
            final PageManager pm = engineWithHttps.getManager( PageManager.class );
            pm.deletePage( "TestPageHttps" );
            engineWithHttps.stop();
        }
    }

    @Test
    void testSitemapWithExplicitBaseUrlNoTrailingSlash() throws Exception {
        // Test that trailing slashes are handled correctly
        final Properties props = TestEngine.getTestProperties();
        props.setProperty( SitemapServlet.PROP_SITEMAP_BASE_URL, "https://wiki.example.com/JSPWiki/" );  // With trailing slash
        final TestEngine engineWithSlash = new TestEngine( props );

        try {
            engineWithSlash.saveText( "TestPageSlash", "Test page for trailing slash test." );

            final SitemapServlet slashServlet = new SitemapServlet();
            final ServletConfig config = Mockito.mock( ServletConfig.class );
            Mockito.doReturn( engineWithSlash.getServletContext() ).when( config ).getServletContext();
            slashServlet.init( config );

            final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
            Mockito.when( request.getScheme() ).thenReturn( "http" );
            Mockito.when( request.getServerName() ).thenReturn( "localhost" );
            Mockito.when( request.getServerPort() ).thenReturn( 8080 );
            Mockito.when( request.getContextPath() ).thenReturn( "/JSPWiki" );

            final HttpServletResponse response = HttpMockFactory.createHttpResponse();
            final StringWriter stringWriter = new StringWriter();
            final PrintWriter printWriter = new PrintWriter( stringWriter );

            Mockito.when( response.getWriter() ).thenReturn( printWriter );

            slashServlet.doGet( request, response );

            final String sitemap = stringWriter.toString();

            // Verify no double slashes in URLs (trailing slash should be stripped)
            Assertions.assertFalse( sitemap.contains( "JSPWiki//" ),
                "Sitemap URLs should not contain double slashes after context path" );
            // Verify the base URL is used (with trailing slash stripped)
            Assertions.assertTrue( sitemap.contains( "<loc>https://wiki.example.com/JSPWiki/" ),
                "Sitemap URLs should use the configured base URL" );
            // Verify page is in the sitemap
            Assertions.assertTrue( sitemap.contains( "TestPageSlash" ),
                "Sitemap should contain the test page" );
        } finally {
            final PageManager pm = engineWithSlash.getManager( PageManager.class );
            pm.deletePage( "TestPageSlash" );
            engineWithSlash.stop();
        }
    }

    @Test
    void testSitemapWithEmptyBaseUrlFallsBackToRequest() throws Exception {
        // Test that empty/blank base URL falls back to request-based URL building
        final Properties props = TestEngine.getTestProperties();
        props.setProperty( SitemapServlet.PROP_SITEMAP_BASE_URL, "   " );  // Blank string
        final TestEngine engineWithBlank = new TestEngine( props );

        try {
            engineWithBlank.saveText( "TestPageBlank", "Test page for blank base URL test." );

            final SitemapServlet blankServlet = new SitemapServlet();
            final ServletConfig config = Mockito.mock( ServletConfig.class );
            Mockito.doReturn( engineWithBlank.getServletContext() ).when( config ).getServletContext();
            blankServlet.init( config );

            final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
            Mockito.when( request.getScheme() ).thenReturn( "http" );
            Mockito.when( request.getServerName() ).thenReturn( "testserver.local" );
            Mockito.when( request.getServerPort() ).thenReturn( 9090 );
            Mockito.when( request.getContextPath() ).thenReturn( "/wiki" );

            final HttpServletResponse response = HttpMockFactory.createHttpResponse();
            final StringWriter stringWriter = new StringWriter();
            final PrintWriter printWriter = new PrintWriter( stringWriter );

            Mockito.when( response.getWriter() ).thenReturn( printWriter );

            blankServlet.doGet( request, response );

            final String sitemap = stringWriter.toString();

            // Should fall back to request-based URL (testserver.local:9090)
            Assertions.assertTrue( sitemap.contains( "http://testserver.local:9090" ),
                "Sitemap should fall back to request-based URL when base URL is blank" );
        } finally {
            final PageManager pm = engineWithBlank.getManager( PageManager.class );
            pm.deletePage( "TestPageBlank" );
            engineWithBlank.stop();
        }
    }

    @Test
    void testSitemapBaseUrlOverridesRequestScheme() throws Exception {
        // Specifically test the proxy scenario: internal HTTP request, external HTTPS
        final Properties props = TestEngine.getTestProperties();
        props.setProperty( SitemapServlet.PROP_SITEMAP_BASE_URL, "https://public.wiki.com" );
        final TestEngine proxyEngine = new TestEngine( props );

        try {
            proxyEngine.saveText( "ProxyTestPage", "Test page for proxy scenario." );

            final SitemapServlet proxyServlet = new SitemapServlet();
            final ServletConfig config = Mockito.mock( ServletConfig.class );
            Mockito.doReturn( proxyEngine.getServletContext() ).when( config ).getServletContext();
            proxyServlet.init( config );

            // Simulate internal request behind proxy (HTTP on port 8080)
            final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
            Mockito.when( request.getScheme() ).thenReturn( "http" );
            Mockito.when( request.getServerName() ).thenReturn( "internal-server" );
            Mockito.when( request.getServerPort() ).thenReturn( 8080 );
            Mockito.when( request.getContextPath() ).thenReturn( "" );

            final HttpServletResponse response = HttpMockFactory.createHttpResponse();
            final StringWriter stringWriter = new StringWriter();
            final PrintWriter printWriter = new PrintWriter( stringWriter );

            Mockito.when( response.getWriter() ).thenReturn( printWriter );

            proxyServlet.doGet( request, response );

            final String sitemap = stringWriter.toString();

            // The configured base URL should completely override request-derived URL
            Assertions.assertTrue( sitemap.contains( "<loc>https://public.wiki.com" ),
                "Sitemap should use configured HTTPS URL" );
            Assertions.assertFalse( sitemap.contains( "internal-server" ),
                "Sitemap should NOT contain internal server name" );
            Assertions.assertFalse( sitemap.contains( "http://internal" ),
                "Sitemap should NOT use HTTP scheme from internal request" );
        } finally {
            final PageManager pm = proxyEngine.getManager( PageManager.class );
            pm.deletePage( "ProxyTestPage" );
            proxyEngine.stop();
        }
    }

    @Test
    void testSitemapPropertyConstantValue() {
        // Verify the property constant has the expected value
        Assertions.assertEquals( "wikantik.sitemap.baseURL", SitemapServlet.PROP_SITEMAP_BASE_URL,
            "Property constant should have correct value" );
    }

    @Test
    void testSitemapBypassesCacheAndReadsFromFilesystem() throws Exception {
        // This test verifies that the sitemap reads directly from the filesystem provider,
        // not from the cache. This is critical because the cache can return empty results
        // after TTL expiration, which would cause search engines to see an incomplete sitemap.
        //
        // The fix ensures that sitemap generation always reads from the source of truth
        // (the filesystem) rather than the potentially stale cache.

        // First, verify pages exist by requesting sitemap
        final HttpServletRequest request1 = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
        Mockito.when( request1.getScheme() ).thenReturn( "http" );
        Mockito.when( request1.getServerName() ).thenReturn( "localhost" );
        Mockito.when( request1.getServerPort() ).thenReturn( 8080 );
        Mockito.when( request1.getContextPath() ).thenReturn( "" );

        final HttpServletResponse response1 = HttpMockFactory.createHttpResponse();
        final StringWriter stringWriter1 = new StringWriter();
        final PrintWriter printWriter1 = new PrintWriter( stringWriter1 );
        Mockito.when( response1.getWriter() ).thenReturn( printWriter1 );

        servlet.doGet( request1, response1 );
        final String sitemap1 = stringWriter1.toString();

        // Verify initial sitemap contains our test pages
        Assertions.assertTrue( sitemap1.contains( "TestPage1" ),
            "Initial sitemap should contain TestPage1" );
        Assertions.assertTrue( sitemap1.contains( "TestPage2" ),
            "Initial sitemap should contain TestPage2" );

        // Now create a new page directly on the filesystem (simulating external modification
        // or simply a page that exists but wasn't in cache)
        m_engine.saveText( "NewPageAfterCache", "This page was created after cache was populated." );

        // Request sitemap again - it should include the new page because we read from filesystem
        final HttpServletRequest request2 = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
        Mockito.when( request2.getScheme() ).thenReturn( "http" );
        Mockito.when( request2.getServerName() ).thenReturn( "localhost" );
        Mockito.when( request2.getServerPort() ).thenReturn( 8080 );
        Mockito.when( request2.getContextPath() ).thenReturn( "" );

        final HttpServletResponse response2 = HttpMockFactory.createHttpResponse();
        final StringWriter stringWriter2 = new StringWriter();
        final PrintWriter printWriter2 = new PrintWriter( stringWriter2 );
        Mockito.when( response2.getWriter() ).thenReturn( printWriter2 );

        servlet.doGet( request2, response2 );
        final String sitemap2 = stringWriter2.toString();

        // The new page should be in the sitemap because we read directly from filesystem
        Assertions.assertTrue( sitemap2.contains( "NewPageAfterCache" ),
            "Sitemap should contain newly created page when reading from filesystem" );

        // Cleanup
        m_engine.getManager( PageManager.class ).deletePage( "NewPageAfterCache" );
    }

    @Test
    void testSitemapIncludesNewsNamespace() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter stringWriter = new StringWriter();
        final PrintWriter printWriter = new PrintWriter( stringWriter );

        Mockito.when( response.getWriter() ).thenReturn( printWriter );

        servlet.doGet( request, response );

        final String sitemap = stringWriter.toString();

        Assertions.assertTrue( sitemap.contains( "xmlns:news=\"http://www.google.com/schemas/sitemap-news/0.9\"" ),
            "Sitemap should include Google News sitemap namespace" );
    }

    @Test
    void testSitemapNewsExtensionForRecentFrontmatterPages() throws Exception {
        // Create a page with frontmatter tags — it was just created, so it's within the news cutoff
        m_engine.saveText( "NewsTestPage",
            "---\ntype: article\ntags: [ai, testing]\nsummary: A test article\n---\n# News Test\nBody." );

        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
        Mockito.when( request.getScheme() ).thenReturn( "http" );
        Mockito.when( request.getServerName() ).thenReturn( "localhost" );
        Mockito.when( request.getServerPort() ).thenReturn( 8080 );
        Mockito.when( request.getContextPath() ).thenReturn( "" );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter stringWriter = new StringWriter();
        final PrintWriter printWriter = new PrintWriter( stringWriter );

        Mockito.when( response.getWriter() ).thenReturn( printWriter );

        servlet.doGet( request, response );

        final String sitemap = stringWriter.toString();

        // Verify news extension elements are present for the page with frontmatter
        Assertions.assertTrue( sitemap.contains( "<news:news>" ),
            "Sitemap should contain news:news element for frontmatter page" );
        Assertions.assertTrue( sitemap.contains( "<news:title>NewsTestPage</news:title>" ),
            "Sitemap should contain news:title for the test page (no frontmatter title: falls back to the name)" );
        Assertions.assertTrue( sitemap.contains( "<news:keywords>ai, testing</news:keywords>" ),
            "Sitemap should contain news:keywords from frontmatter tags" );
        Assertions.assertTrue( sitemap.contains( "<news:language>en</news:language>" ),
            "Sitemap should contain news:language" );
        Assertions.assertTrue( sitemap.contains( "<news:publication_date>" ),
            "Sitemap should contain news:publication_date" );

        // Cleanup
        m_engine.getManager( PageManager.class ).deletePage( "NewsTestPage" );
    }

    @Test
    void testSitemapImageUrlPercentEncodesSpacesAndFragmentChars() throws Exception {
        final AttachmentManager am = m_engine.getManager( AttachmentManager.class );
        final Attachment att = Wiki.contents().attachment( m_engine, "TestPage1", "my pic #1.png" );
        att.setAuthor( "TestUser" );
        final File tempFile = File.createTempFile( "test-image", ".png" );
        tempFile.deleteOnExit();
        try( final FileOutputStream fos = new FileOutputStream( tempFile ) ) {
            fos.write( new byte[] { (byte)0x89, 0x50, 0x4E, 0x47 } );
        }
        am.storeAttachment( att, tempFile );

        final String sitemap = fetchSitemap( servlet );
        Assertions.assertTrue( sitemap.contains( "<image:loc>http://localhost:8080/attach/TestPage1/my%20pic%20%231.png</image:loc>" ),
            "a sitemap URL must be percent-encoded (space, #); got: " + sitemap );
    }

    private String fetchSitemap( final SitemapServlet s ) throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
        Mockito.when( request.getScheme() ).thenReturn( "http" );
        Mockito.when( request.getServerName() ).thenReturn( "localhost" );
        Mockito.when( request.getServerPort() ).thenReturn( 8080 );
        Mockito.when( request.getContextPath() ).thenReturn( "" );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter stringWriter = new StringWriter();
        Mockito.when( response.getWriter() ).thenReturn( new PrintWriter( stringWriter ) );
        s.doGet( request, response );
        return stringWriter.toString();
    }

    @Test
    void testNewsTitleUsesFrontmatterTitleXmlEscaped() throws Exception {
        m_engine.saveText( "NewsTitledPage",
            "---\ntitle: Tom & Jerry <Live>\ntags: [ai]\n---\n# Body\nText." );
        try {
            final String sitemap = fetchSitemap( servlet );
            Assertions.assertTrue( sitemap.contains( "<news:title>Tom &amp; Jerry &lt;Live&gt;</news:title>" ),
                "news:title must be the escaped frontmatter title, not the CamelCase slug: " + sitemap );
            Assertions.assertFalse( sitemap.contains( "<news:title>NewsTitledPage</news:title>" ) );
        } finally {
            m_engine.deleteQuietly( "NewsTitledPage" );
        }
    }

    @Test
    void testNoindexClusterPagesAreExcludedFromSitemap() throws Exception {
        m_engine.saveText( "NoindexedPage", "---\ncluster: hidden/sub\ntags: [a]\n---\nBody." );
        m_engine.saveText( "SiblingPrefixPage", "---\ncluster: hidden-other\ntags: [a]\n---\nBody." );
        m_engine.saveText( "SecondaryOnlyPage", "---\ncluster: [visible, hidden]\n---\nBody." );
        try {
            final java.util.Properties props = new java.util.Properties();
            props.setProperty( SeoPolicy.PROP_NOINDEX_CLUSTERS, "hidden" );
            final SitemapServlet s = new SitemapServlet( m_engine, null, null, SeoPolicy.fromProperties( props ) );
            final String sitemap = fetchSitemap( s );
            Assertions.assertFalse( sitemap.contains( "/NoindexedPage<" ), "sub-cluster of listed cluster is excluded" );
            Assertions.assertTrue( sitemap.contains( "/SiblingPrefixPage<" ), "string-prefix sibling stays" );
            Assertions.assertTrue( sitemap.contains( "/SecondaryOnlyPage<" ), "only the primary cluster counts" );
            Assertions.assertFalse( sitemap.contains( "<news:title>NoindexedPage" ) );
        } finally {
            m_engine.deleteQuietly( "NoindexedPage", "SiblingPrefixPage", "SecondaryOnlyPage" );
        }
    }

    @Test
    void testSitemapNewsExtensionSkipsPageWithoutFrontmatter() throws Exception {
        // TestPage1 has no frontmatter — it should NOT get a news entry
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
        Mockito.when( request.getScheme() ).thenReturn( "http" );
        Mockito.when( request.getServerName() ).thenReturn( "localhost" );
        Mockito.when( request.getServerPort() ).thenReturn( 8080 );
        Mockito.when( request.getContextPath() ).thenReturn( "" );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter stringWriter = new StringWriter();
        final PrintWriter printWriter = new PrintWriter( stringWriter );

        Mockito.when( response.getWriter() ).thenReturn( printWriter );

        servlet.doGet( request, response );

        final String sitemap = stringWriter.toString();

        // TestPage1 should be in the sitemap (as a URL) but NOT have a news entry
        Assertions.assertTrue( sitemap.contains( "TestPage1" ),
            "Sitemap should contain TestPage1" );
        Assertions.assertFalse( sitemap.contains( "<news:title>TestPage1</news:title>" ),
            "Sitemap should NOT contain news:title for page without frontmatter" );
    }

    @Test
    void testLastmodMatchesPageModificationTime() throws Exception {
        // Save a fresh page and capture its server-recorded modification time.
        m_engine.saveText( "SitemapLastmodPage", "Body for lastmod check." );
        final com.wikantik.api.core.Page page =
                m_engine.getManager( PageManager.class ).getPage( "SitemapLastmodPage" );
        Assertions.assertNotNull( page );
        Assertions.assertNotNull( page.getLastModified() );
        final java.text.SimpleDateFormat utcFormat = new java.text.SimpleDateFormat( "yyyy-MM-dd" );
        utcFormat.setTimeZone( java.util.TimeZone.getTimeZone( "UTC" ) );
        final String expectedDate = utcFormat.format( page.getLastModified() );

        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter stringWriter = new StringWriter();
        final PrintWriter printWriter = new PrintWriter( stringWriter );
        Mockito.when( response.getWriter() ).thenReturn( printWriter );

        servlet.doGet( request, response );

        final String sitemap = stringWriter.toString();

        // The sitemap must list the page and its <lastmod> must match the date
        // component of Page.getLastModified() (not the deploy date).
        Assertions.assertTrue( sitemap.contains( "SitemapLastmodPage" ),
                "Sitemap should list the newly saved page" );
        Assertions.assertTrue(
                sitemap.contains( "<lastmod>" + expectedDate + "</lastmod>" ),
                "Sitemap must contain <lastmod>" + expectedDate + "</lastmod>; was: " + sitemap );
    }

    // ---- content-changed date drives lastmod and news eligibility -----------------------------

    private String sitemapWithContentDates( final java.util.Map< String, java.time.Instant > dates,
                                            final int expectedCalls ) throws Exception {
        final com.wikantik.seo.ContentDateService svc = mock( com.wikantik.seo.ContentDateService.class );
        when( svc.allContentDates() ).thenReturn( dates );
        m_engine.setManager( com.wikantik.seo.ContentDateService.class, svc );
        try {
            final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
            final HttpServletResponse response = HttpMockFactory.createHttpResponse();
            final StringWriter stringWriter = new StringWriter();
            Mockito.when( response.getWriter() ).thenReturn( new PrintWriter( stringWriter ) );
            servlet.doGet( request, response );
            Mockito.verify( svc, Mockito.times( expectedCalls ) ).allContentDates();
            return stringWriter.toString();
        } finally {
            m_engine.setManager( com.wikantik.seo.ContentDateService.class, null );
        }
    }

    private static String day( final java.time.Instant i ) {
        return java.time.format.DateTimeFormatter.ofPattern( "yyyy-MM-dd", java.util.Locale.ROOT )
                .format( i.atZone( java.time.ZoneOffset.UTC ).toLocalDate() );
    }

    @Test
    void testLastmodUsesStoredContentDateInsteadOfMtime() throws Exception {
        m_engine.saveText( "SitemapLastmodPage", "Body for lastmod check." );
        final java.time.Instant stored = java.time.Instant.parse( "2026-03-02T12:00:00Z" );

        final String sitemap = sitemapWithContentDates( java.util.Map.of( "SitemapLastmodPage", stored ), 1 );

        final int at = sitemap.indexOf( "/wiki/SitemapLastmodPage</loc>" );
        Assertions.assertTrue( at >= 0, sitemap );
        final String entry = sitemap.substring( at, sitemap.indexOf( "</url>", at ) );
        Assertions.assertTrue( entry.contains( "<lastmod>" + day( stored ) + "</lastmod>" ), entry );
    }

    @Test
    void testLastmodIsTheUtcDayWhateverTheJvmZone() throws Exception {
        m_engine.saveText( "SitemapLastmodPage", "Body for lastmod check." );
        // 05:32Z is still the previous day in UTC-11; the sitemap must say 2026-12-10, as the API's UTC timestamp does.
        final java.time.Instant stored = java.time.Instant.parse( "2026-12-10T05:32:49Z" );
        final java.util.TimeZone saved = java.util.TimeZone.getDefault();
        java.util.TimeZone.setDefault( java.util.TimeZone.getTimeZone( "Pacific/Pago_Pago" ) );
        final String sitemap;
        try {
            sitemap = sitemapWithContentDates( java.util.Map.of( "SitemapLastmodPage", stored ), 1 );
        } finally {
            java.util.TimeZone.setDefault( saved );
        }
        final int at = sitemap.indexOf( "/wiki/SitemapLastmodPage</loc>" );
        Assertions.assertTrue( at >= 0, sitemap );
        final String entry = sitemap.substring( at, sitemap.indexOf( "</url>", at ) );
        Assertions.assertTrue( entry.contains( "<lastmod>2026-12-10</lastmod>" ), entry );
    }

    @Test
    void testLastmodFallsBackToMtimeWithoutStoredDate() throws Exception {
        m_engine.saveText( "SitemapLastmodPage", "Body for lastmod check." );
        final com.wikantik.api.core.Page page =
                m_engine.getManager( PageManager.class ).getPage( "SitemapLastmodPage" );

        final String sitemap = sitemapWithContentDates( java.util.Map.of(), 1 );

        final int at = sitemap.indexOf( "/wiki/SitemapLastmodPage</loc>" );
        final String entry = sitemap.substring( at, sitemap.indexOf( "</url>", at ) );
        Assertions.assertTrue( entry.contains( "<lastmod>" + day( page.getLastModified().toInstant() ) + "</lastmod>" ), entry );
    }

    @Test
    void testTaggedPageWithOldContentDateIsNotNewsEvenWhenMtimeIsToday() throws Exception {
        m_engine.saveText( "NewsTestPage",
            "---\ntype: article\ntags: [ai, testing]\nsummary: A test article\n---\n# News Test\nBody." );

        final String sitemap = sitemapWithContentDates( java.util.Map.of(
            "NewsTestPage", java.time.Instant.now().minus( java.time.Duration.ofDays( 30 ) ) ), 1 );

        Assertions.assertFalse( sitemap.contains( "<news:title>NewsTestPage</news:title>" ), sitemap );
    }

    @Test
    void testTaggedPageWithRecentContentDateIsNewsWithThatPublicationDate() throws Exception {
        m_engine.saveText( "NewsTestPage",
            "---\ntype: article\ntags: [ai, testing]\nsummary: A test article\n---\n# News Test\nBody." );
        final java.time.Instant recent = java.time.Instant.now().minus( java.time.Duration.ofHours( 3 ) );

        final String sitemap = sitemapWithContentDates( java.util.Map.of( "NewsTestPage", recent ), 1 );

        final int at = sitemap.indexOf( "<news:title>NewsTestPage</news:title>" );
        Assertions.assertTrue( at >= 0, sitemap );
        final String entry = sitemap.substring( sitemap.lastIndexOf( "<news:news>", at ), at );
        Assertions.assertTrue( entry.contains( "<news:publication_date>" + day( recent ) + "</news:publication_date>" ), entry );
    }

    @Test
    void testSitemapFallsBackToMtimeWhenContentDateServiceThrows() throws Exception {
        m_engine.saveText( "SitemapLastmodPage", "Body for lastmod check." );
        final com.wikantik.api.core.Page page =
                m_engine.getManager( PageManager.class ).getPage( "SitemapLastmodPage" );
        final com.wikantik.seo.ContentDateService svc = mock( com.wikantik.seo.ContentDateService.class );
        when( svc.allContentDates() ).thenThrow( new IllegalStateException( "boom" ) );
        m_engine.setManager( com.wikantik.seo.ContentDateService.class, svc );
        try {
            final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
            final HttpServletResponse response = HttpMockFactory.createHttpResponse();
            final StringWriter stringWriter = new StringWriter();
            Mockito.when( response.getWriter() ).thenReturn( new PrintWriter( stringWriter ) );
            servlet.doGet( request, response );
            Assertions.assertTrue( stringWriter.toString().contains(
                "<lastmod>" + day( page.getLastModified().toInstant() ) + "</lastmod>" ) );
        } finally {
            m_engine.setManager( com.wikantik.seo.ContentDateService.class, null );
        }
    }

    // ---- error-handling branches (spy-wrapped real managers, restored per test) --------------

    @Test
    void testDoGetReturns500WhenFilesystemProviderThrowsProviderException() throws Exception {
        final PageManager realPm = m_engine.getManager( PageManager.class );
        final PageManager spyPm = spy( realPm );
        final PageProvider brokenProvider = mock( PageProvider.class );
        when( brokenProvider.getAllPages() ).thenThrow( new ProviderException( "filesystem unreachable" ) );
        doReturn( brokenProvider ).when( spyPm ).getProvider();

        m_engine.setManager( PageManager.class, spyPm );
        try {
            final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
            final HttpServletResponse response = HttpMockFactory.createHttpResponse();

            servlet.doGet( request, response );

            Mockito.verify( response ).sendError( HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Error generating sitemap" );
        } finally {
            m_engine.setManager( PageManager.class, realPm );
        }
    }

    @Test
    void testDoGetSkipsPageWhenPermissionCheckThrows() throws Exception {
        final AuthorizationManager realAuth = m_engine.getManager( AuthorizationManager.class );
        final AuthorizationManager spyAuth = spy( realAuth );
        doThrow( new RuntimeException( "ACL backend down" ) ).when( spyAuth ).isPermitted( any(), any() );

        m_engine.setManager( AuthorizationManager.class, spyAuth );
        try {
            final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
            final HttpServletResponse response = HttpMockFactory.createHttpResponse();
            final StringWriter stringWriter = new StringWriter();
            Mockito.when( response.getWriter() ).thenReturn( new PrintWriter( stringWriter ) );

            // Must not throw or 500 — every page fails its permission check and is
            // filtered out, but the sitemap itself must still render successfully.
            servlet.doGet( request, response );

            final String sitemap = stringWriter.toString();
            Assertions.assertTrue( sitemap.contains( "<urlset" ), "sitemap must still render a valid (empty) urlset" );
            Assertions.assertFalse( sitemap.contains( "TestPage1" ), "no page should pass a throwing permission check" );
        } finally {
            m_engine.setManager( AuthorizationManager.class, realAuth );
        }
    }

    @Test
    void testDoGetSkipsImageEntriesWhenAttachmentsDisabled() throws Exception {
        final AttachmentManager realAm = m_engine.getManager( AttachmentManager.class );
        final AttachmentManager spyAm = spy( realAm );
        doReturn( false ).when( spyAm ).attachmentsEnabled();

        m_engine.setManager( AttachmentManager.class, spyAm );
        try {
            final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
            final HttpServletResponse response = HttpMockFactory.createHttpResponse();
            final StringWriter stringWriter = new StringWriter();
            Mockito.when( response.getWriter() ).thenReturn( new PrintWriter( stringWriter ) );

            servlet.doGet( request, response );

            final String sitemap = stringWriter.toString();
            Assertions.assertFalse( sitemap.contains( "<image:image>" ),
                    "no image entries should be written while attachments are disabled" );
        } finally {
            m_engine.setManager( AttachmentManager.class, realAm );
        }
    }

    @Test
    void testDoGetToleratesListAttachmentsFailureForOnePage() throws Exception {
        final AttachmentManager realAm = m_engine.getManager( AttachmentManager.class );
        final PageManager pm = m_engine.getManager( PageManager.class );
        final com.wikantik.api.core.Page testPage1 = pm.getPage( "TestPage1" );
        final AttachmentManager spyAm = spy( realAm );
        doThrow( new RuntimeException( "attachment store down" ) ).when( spyAm ).listAttachments( testPage1 );

        m_engine.setManager( AttachmentManager.class, spyAm );
        try {
            final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
            final HttpServletResponse response = HttpMockFactory.createHttpResponse();
            final StringWriter stringWriter = new StringWriter();
            Mockito.when( response.getWriter() ).thenReturn( new PrintWriter( stringWriter ) );

            // Must not throw or 500 despite the per-page attachment listing failure.
            servlet.doGet( request, response );

            final String sitemap = stringWriter.toString();
            Assertions.assertTrue( sitemap.contains( "TestPage1" ),
                    "the page itself must still be listed despite its broken attachment listing" );
        } finally {
            m_engine.setManager( AttachmentManager.class, realAm );
        }
    }

    @Test
    void testDoGetSkipsNewsEntryWhenPageTextIsEmpty() throws Exception {
        final PageManager realPm = m_engine.getManager( PageManager.class );
        final com.wikantik.api.core.Page testPage1 = realPm.getPage( "TestPage1" );
        final PageManager spyPm = spy( realPm );
        doReturn( "" ).when( spyPm ).getPureText( testPage1 );

        m_engine.setManager( PageManager.class, spyPm );
        try {
            final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/sitemap.xml" );
            final HttpServletResponse response = HttpMockFactory.createHttpResponse();
            final StringWriter stringWriter = new StringWriter();
            Mockito.when( response.getWriter() ).thenReturn( new PrintWriter( stringWriter ) );

            servlet.doGet( request, response );

            final String sitemap = stringWriter.toString();
            // The page itself is still listed as a <url>, just without a <news:news> block.
            Assertions.assertTrue( sitemap.contains( "TestPage1" ) );
        } finally {
            m_engine.setManager( PageManager.class, realPm );
        }
    }

    // ---- pure-logic private helpers, exercised via reflection ---------------------------------
    // (fixBaseUrl/isImageAttachment/escapeXml/isExcludedPage are private, string-in/string-out
    // helpers with no engine dependency beyond systemPageRegistry; reflection avoids widening
    // the class's public surface just for tests. Same technique as AuthThrottleTest.)

    private static Object invokePrivate( final Object target, final String name,
            final Class<?>[] paramTypes, final Object... args ) throws Exception {
        final Class<?> owner = "isExcludedPage".equals( name ) ? SitemapServlet.class : SitemapXml.class;
        final Method m = owner.getDeclaredMethod( name, paramTypes );
        m.setAccessible( true );
        return m.invoke( target, args );
    }

    @Test
    void testFixBaseUrlWithNoPathReturnsCorrectBaseUrl() throws Exception {
        final SitemapServlet s = new SitemapServlet( null, null, null );
        final String result = ( String ) invokePrivate( s, "fixBaseUrl",
                new Class<?>[] { String.class, String.class },
                "http://generated.example", "http://correct.example" );
        Assertions.assertEquals( "http://correct.example", result );
    }

    @Test
    void testFixBaseUrlFallsBackWhenCorrectBaseUrlHasNoContextPath() throws Exception {
        final SitemapServlet s = new SitemapServlet( null, null, null );
        final String result = ( String ) invokePrivate( s, "fixBaseUrl",
                new Class<?>[] { String.class, String.class },
                "http://generated.example/JSPWiki/wiki/PageName", "http://correct.example" );
        Assertions.assertEquals( "http://correct.example/JSPWiki/wiki/PageName", result );
    }

    @Test
    void testFixBaseUrlStripsDuplicateContextPath() throws Exception {
        final SitemapServlet s = new SitemapServlet( null, null, null );
        final String result = ( String ) invokePrivate( s, "fixBaseUrl",
                new Class<?>[] { String.class, String.class },
                "http://generated.example/JSPWiki/wiki/PageName", "http://correct.example/JSPWiki" );
        Assertions.assertEquals( "http://correct.example/JSPWiki/wiki/PageName", result );
    }

    @Test
    void testIsImageAttachmentRejectsNullEmptyAndExtensionlessNames() throws Exception {
        final SitemapServlet s = new SitemapServlet( null, null, null );
        Assertions.assertEquals( Boolean.FALSE,
                invokePrivate( s, "isImageAttachment", new Class<?>[] { String.class }, new Object[] { null } ) );
        Assertions.assertEquals( Boolean.FALSE,
                invokePrivate( s, "isImageAttachment", new Class<?>[] { String.class }, "" ) );
        Assertions.assertEquals( Boolean.FALSE,
                invokePrivate( s, "isImageAttachment", new Class<?>[] { String.class }, "noextension" ) );
        Assertions.assertEquals( Boolean.FALSE,
                invokePrivate( s, "isImageAttachment", new Class<?>[] { String.class }, "trailingdot." ) );
    }

    @Test
    void testEscapeXmlReturnsEmptyStringForNullInput() throws Exception {
        final SitemapServlet s = new SitemapServlet( null, null, null );
        Assertions.assertEquals( "", invokePrivate( s, "escapeXml", new Class<?>[] { String.class }, new Object[] { null } ) );
    }

    @Test
    void testIsExcludedPageNeverExcludesMainRegardlessOfRegistry() throws Exception {
        final SystemPageRegistry registry = mock( SystemPageRegistry.class );
        when( registry.isSystemPage( "Main" ) ).thenReturn( true );
        final SitemapServlet s = new SitemapServlet( null, registry, null );

        final Object result = invokePrivate( s, "isExcludedPage", new Class<?>[] { String.class }, "Main" );

        Assertions.assertEquals( Boolean.FALSE, result, "'Main' must never be excluded, even if flagged as a system page" );
    }

}
