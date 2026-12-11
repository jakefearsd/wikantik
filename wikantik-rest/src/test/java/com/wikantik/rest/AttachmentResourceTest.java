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
package com.wikantik.rest;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;
import com.wikantik.auth.SessionMonitor;
import com.wikantik.auth.apikeys.ApiKeyPrincipalRequest;
import com.wikantik.auth.apikeys.ApiKeyService;
import com.wikantik.api.core.Attachment;
import com.wikantik.api.spi.Wiki;
import com.wikantik.api.managers.AttachmentManager;
import com.wikantik.api.managers.PageManager;

import jakarta.servlet.ServletConfig;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.Part;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.ByteArrayInputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class AttachmentResourceTest {

    private static TestEngine engine;
    private static AttachmentResource servlet;
    private static AttachmentManager realAttachmentManager;
    private final Gson gson = new Gson();

    // Per-class engine (see RestTestSupport javadoc). RestAttachPage is a shared
    // fixture that many tests attach files to (and a few tests swap
    // AttachmentManager for a throwing mock) — restoreEngineState() below undoes
    // both after every test so the page is pristine again (testListAttachmentsEmptyPage
    // asserts a zero attachment count and must not see a previous test's leftovers).
    @BeforeAll
    static void startEngine() throws Exception {
        final Properties props = TestEngine.getTestProperties();
        // A REAL system page (the engine's own SystemPageRegistry, no isSystemPage override)
        props.setProperty( "wikantik.systemPages.extraPatterns", "RestRealSysPage" );
        engine = new TestEngine( props );

        // Create a test page
        engine.saveText( "RestAttachPage", "Page with attachments." );
        engine.saveText( "RestRealSysPage", "A real system page." );
        realAttachmentManager = engine.getManager( AttachmentManager.class );

        servlet = new AttachmentResource();
        final ServletConfig config = Mockito.mock( ServletConfig.class );
        Mockito.doReturn( engine.getServletContext() ).when( config ).getServletContext();
        servlet.init( config );
    }

    @AfterAll
    static void stopEngine() {
        if ( engine != null ) {
            engine.stop();
        }
    }

    @BeforeEach
    void setUp() {
        // saveText() above (and any earlier test) may have logged the shared mock
        // HttpSession (id "mock-session") in as admin. Evict that cached WikiSession
        // before every test — not just once — so each test starts from a genuine
        // anonymous session regardless of what an earlier test in the class did;
        // otherwise the permission-enforcement tests would inherit admin's
        // AllPermission and never see 403.
        anonymizeMockSession();
    }

    /** Clears the shared mock WikiSession so the next request resolves as anonymous. */
    private void anonymizeMockSession() {
        SessionMonitor.getInstance( engine ).remove( HttpMockFactory.SHARED_SESSION_ID );
    }

    @AfterEach
    void tearDown() throws Exception {
        // Undo any AttachmentManager swap from a throwing-mock test so later
        // tests hit the real manager again.
        engine.setManager( AttachmentManager.class, realAttachmentManager );
        // RestAttachPage is shared by the whole class; strip whatever attachments
        // the test just added so the next test sees a pristine page again.
        try {
            final PageManager pm = engine.getManager( PageManager.class );
            for ( final Attachment att : realAttachmentManager.listAttachments( pm.getPage( "RestAttachPage" ) ) ) {
                realAttachmentManager.deleteAttachment( att );
            }
        } catch ( final Exception e ) { /* ignore — best-effort cleanup */ }
    }

    @Test
    void testListAttachmentsEmptyPage() throws Exception {
        final String json = doGet( "RestAttachPage" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertEquals( "RestAttachPage", obj.get( "page" ).getAsString() );
        assertTrue( obj.has( "attachments" ) );
        assertTrue( obj.get( "attachments" ).isJsonArray() );
        assertEquals( 0, obj.get( "count" ).getAsInt() );
    }

    @Test
    void testListAttachmentsWithAttachment() throws Exception {
        // Store an attachment
        final AttachmentManager am = engine.getManager( AttachmentManager.class );
        final Attachment att = Wiki.contents().attachment( engine, "RestAttachPage", "test.txt" );
        am.storeAttachment( att, new ByteArrayInputStream( "hello".getBytes( StandardCharsets.UTF_8 ) ) );

        final String json = doGet( "RestAttachPage" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertEquals( "RestAttachPage", obj.get( "page" ).getAsString() );
        final JsonArray attachments = obj.getAsJsonArray( "attachments" );
        assertEquals( 1, attachments.size() );
        assertEquals( 1, obj.get( "count" ).getAsInt() );

        final JsonObject entry = attachments.get( 0 ).getAsJsonObject();
        assertTrue( entry.has( "name" ) );
        assertTrue( entry.has( "fileName" ) );
        assertTrue( entry.has( "size" ) );
        assertTrue( entry.has( "version" ) );
        assertTrue( entry.has( "lastModified" ) );
    }

    @Test
    void testListAttachmentsPageNotFound() throws Exception {
        final String json = doGet( "NonExistentPage12345" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 404, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testDownloadAttachmentNotFound() throws Exception {
        final String json = doGet( "RestAttachPage/nonexistent.txt" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 404, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testDeleteAttachmentNotFound() throws Exception {
        final String json = doDelete( "RestAttachPage/nonexistent.txt" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        // Anonymous users lack delete permission, so the authorization check
        // fires before the not-found check.  This is correct security behavior:
        // don't reveal resource existence to unauthorized users.
        assertEquals( 403, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testDeleteAttachmentMissingFileName() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/attachments/RestAttachPage" );
        Mockito.doReturn( "/RestAttachPage" ).when( request ).getPathInfo();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doDelete( request, response );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testMissingPageName() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/attachments" );
        Mockito.doReturn( null ).when( request ).getPathInfo();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doGet( request, response );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testDownloadExistingAttachment() throws Exception {
        // Store an attachment
        final AttachmentManager am = engine.getManager( AttachmentManager.class );
        final Attachment att = Wiki.contents().attachment( engine, "RestAttachPage", "download.txt" );
        am.storeAttachment( att, new ByteArrayInputStream( "download content".getBytes( StandardCharsets.UTF_8 ) ) );

        // Download the attachment
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/attachments/RestAttachPage/download.txt" );
        Mockito.doReturn( "/RestAttachPage/download.txt" ).when( request ).getPathInfo();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
        final jakarta.servlet.ServletOutputStream sos = new jakarta.servlet.ServletOutputStream() {
            @Override public void write( final int b ) { baos.write( b ); }
            @Override public boolean isReady() { return true; }
            @Override public void setWriteListener( final jakarta.servlet.WriteListener listener ) { }
        };
        Mockito.doReturn( sos ).when( response ).getOutputStream();

        servlet.doGet( request, response );

        final String downloaded = baos.toString( StandardCharsets.UTF_8 );
        assertEquals( "download content", downloaded,
                "Downloaded content should match uploaded content" );
        Mockito.verify( response ).setContentType( "text/plain" );
        Mockito.verify( response ).setHeader( Mockito.eq( "Content-Disposition" ),
                Mockito.contains( "download.txt" ) );
    }

    @Test
    void testUploadAttachmentRequiresPermission() throws Exception {
        // Anonymous users lack "upload" permission, so upload returns 403 before
        // the file part is even checked. This verifies permission enforcement.
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/attachments/RestAttachPage" );
        Mockito.doReturn( "/RestAttachPage" ).when( request ).getPathInfo();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doPost( request, response );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 403, obj.get( "status" ).getAsInt(),
                "Anonymous upload should return 403 Forbidden" );
    }

    @Test
    void testUploadAttachmentMissingPageName() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/attachments" );
        Mockito.doReturn( null ).when( request ).getPathInfo();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doPost( request, response );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testDeleteMissingPageAndFileReturns400() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/attachments" );
        Mockito.doReturn( null ).when( request ).getPathInfo();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doDelete( request, response );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
    }

    @Test
    void testDownloadBinaryAttachment() throws Exception {
        // Store a binary attachment with an unknown extension to cover the
        // content-type fallback to "application/octet-stream"
        final AttachmentManager am = engine.getManager( AttachmentManager.class );
        final byte[] binaryData = new byte[] { 0x00, 0x01, 0x02, 0x03 };
        final Attachment att = Wiki.contents().attachment( engine, "RestAttachPage", "data.xyz" );
        am.storeAttachment( att, new ByteArrayInputStream( binaryData ) );

        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/attachments/RestAttachPage/data.xyz" );
        Mockito.doReturn( "/RestAttachPage/data.xyz" ).when( request ).getPathInfo();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
        final jakarta.servlet.ServletOutputStream sos = new jakarta.servlet.ServletOutputStream() {
            @Override public void write( final int b ) { baos.write( b ); }
            @Override public boolean isReady() { return true; }
            @Override public void setWriteListener( final jakarta.servlet.WriteListener listener ) { }
        };
        Mockito.doReturn( sos ).when( response ).getOutputStream();

        servlet.doGet( request, response );

        final byte[] downloaded = baos.toByteArray();
        assertArrayEquals( binaryData, downloaded,
                "Downloaded binary content should match uploaded" );
        // Unknown extension should fall back to application/octet-stream
        Mockito.verify( response ).setContentType( "application/octet-stream" );
    }

    @Test
    void testListAttachmentsWithMultipleFiles() throws Exception {
        final AttachmentManager am = engine.getManager( AttachmentManager.class );
        am.storeAttachment(
                Wiki.contents().attachment( engine, "RestAttachPage", "file1.txt" ),
                new ByteArrayInputStream( "content1".getBytes( StandardCharsets.UTF_8 ) ) );
        am.storeAttachment(
                Wiki.contents().attachment( engine, "RestAttachPage", "file2.txt" ),
                new ByteArrayInputStream( "content2".getBytes( StandardCharsets.UTF_8 ) ) );

        final String json = doGet( "RestAttachPage" );
        final JsonObject obj = gson.fromJson( json, JsonObject.class );

        assertEquals( "RestAttachPage", obj.get( "page" ).getAsString() );
        final JsonArray attachments = obj.getAsJsonArray( "attachments" );
        assertEquals( 2, attachments.size(), "Should have 2 attachments" );
        assertEquals( 2, obj.get( "count" ).getAsInt() );

        // Verify attachment entry structure has specific field values
        for ( int i = 0; i < attachments.size(); i++ ) {
            final JsonObject entry = attachments.get( i ).getAsJsonObject();
            final String fileName = entry.get( "fileName" ).getAsString();
            assertTrue( "file1.txt".equals( fileName ) || "file2.txt".equals( fileName ),
                    "Attachment fileName should be file1.txt or file2.txt, got: " + fileName );
            assertTrue( entry.get( "version" ).getAsInt() >= 1, "Version should be >= 1" );
            assertTrue( entry.get( "size" ).getAsLong() > 0, "Size should be positive" );
        }
    }

    // ----- Path parsing tests -----

    @Test
    void testParseAttachmentPathListOnly() {
        final String[] result = AttachmentResource.parseAttachmentPath( "RestAttachPage" );
        assertEquals( "RestAttachPage", result[0] );
        assertNull( result[1] );
    }

    @Test
    void testParseAttachmentPathWithFile() {
        final String[] result = AttachmentResource.parseAttachmentPath( "RestAttachPage/beach.jpg" );
        assertEquals( "RestAttachPage", result[0] );
        assertEquals( "beach.jpg", result[1] );
    }

    @Test
    void testParseAttachmentPathHierarchicalPage() {
        final String[] result = AttachmentResource.parseAttachmentPath( "docs/admin/ReleaseNotes" );
        assertEquals( "docs/admin/ReleaseNotes", result[0] );
        assertNull( result[1] );
    }

    @Test
    void testParseAttachmentPathHierarchicalPageWithFile() {
        final String[] result = AttachmentResource.parseAttachmentPath( "docs/admin/ReleaseNotes/beach.jpg" );
        assertEquals( "docs/admin/ReleaseNotes", result[0] );
        assertEquals( "beach.jpg", result[1] );
    }

    // ----- Rename tests -----

    @Test
    void testRenameUsesEditPermission() throws Exception {
        // The test security policy grants anonymous "edit" but NOT "upload".
        // Previously rename required "upload" and anonymous got 403; now it requires
        // "edit" so anonymous passes the permission gate and the rename succeeds.
        final AttachmentManager am = engine.getManager( AttachmentManager.class );
        am.storeAttachment(
                Wiki.contents().attachment( engine, "RestAttachPage", "toRename.txt" ),
                new ByteArrayInputStream( "content".getBytes( StandardCharsets.UTF_8 ) ) );

        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/attachments/RestAttachPage/toRename.txt" );
        Mockito.doReturn( "/RestAttachPage/toRename.txt" ).when( request ).getPathInfo();
        Mockito.doReturn( "application/json" ).when( request ).getContentType();
        Mockito.doReturn( new java.io.BufferedReader( new java.io.StringReader( "{\"newName\":\"renamed.txt\"}" ) ) )
                .when( request ).getReader();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doPut( request, response );

        final String body = sw.toString();
        final JsonObject obj = gson.fromJson( body, JsonObject.class );
        assertFalse( obj.has( "error" ) && obj.get( "error" ).getAsBoolean(),
                "Anonymous rename should pass the edit-based permission check but got: " + body );
        assertTrue( obj.get( "success" ).getAsBoolean(), "Rename should succeed" );
        assertEquals( "renamed.txt", obj.get( "fileName" ).getAsString() );
    }

    @Test
    void testRenameOntoExistingFileIsConflictAndKeepsBoth() throws Exception {
        final AttachmentManager am = engine.getManager( AttachmentManager.class );
        am.storeAttachment( Wiki.contents().attachment( engine, "RestAttachPage", "src.txt" ),
                new ByteArrayInputStream( "source".getBytes( StandardCharsets.UTF_8 ) ) );
        am.storeAttachment( Wiki.contents().attachment( engine, "RestAttachPage", "taken.txt" ),
                new ByteArrayInputStream( "taken".getBytes( StandardCharsets.UTF_8 ) ) );

        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/attachments/RestAttachPage/src.txt" );
        Mockito.doReturn( "/RestAttachPage/src.txt" ).when( request ).getPathInfo();
        Mockito.doReturn( "application/json" ).when( request ).getContentType();
        Mockito.doReturn( new java.io.BufferedReader( new java.io.StringReader( "{\"newName\":\"taken.txt\"}" ) ) )
                .when( request ).getReader();
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doPut( request, response );

        Mockito.verify( response ).setStatus( HttpServletResponse.SC_CONFLICT );
        assertNotNull( am.getAttachmentInfo( "RestAttachPage/src.txt" ), "source must survive" );
        try ( java.io.InputStream in = am.getAttachmentStream( am.getAttachmentInfo( "RestAttachPage/taken.txt" ) ) ) {
            assertEquals( "taken", new String( in.readAllBytes(), StandardCharsets.UTF_8 ) );
        }
    }

    @Test
    void testRenameMissingFileName() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/attachments/RestAttachPage" );
        Mockito.doReturn( "/RestAttachPage" ).when( request ).getPathInfo();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doPut( request, response );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
    }

    // ----- Internal-error (500) branches -----

    @Test
    void testListAttachmentsInternalErrorReturns500() throws Exception {
        final AttachmentManager throwing = Mockito.mock( AttachmentManager.class );
        Mockito.doThrow( new RuntimeException( "listing boom" ) ).when( throwing ).listAttachments( Mockito.any() );
        engine.setManager( AttachmentManager.class, throwing );

        final JsonObject obj = gson.fromJson( doGet( "RestAttachPage" ), JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 500, obj.get( "status" ).getAsInt() );
        assertEquals( "Error listing attachments; see server log", obj.get( "message" ).getAsString(),
                "an internal exception message must not reach the client" );
    }

    @Test
    void testDownloadAttachmentInternalErrorReturns500() throws Exception {
        final AttachmentManager throwing = Mockito.mock( AttachmentManager.class );
        Mockito.doThrow( new RuntimeException( "download boom" ) )
                .when( throwing ).getAttachmentInfo( "RestAttachPage/x.txt" );
        engine.setManager( AttachmentManager.class, throwing );

        final JsonObject obj = gson.fromJson( doGet( "RestAttachPage/x.txt" ), JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 500, obj.get( "status" ).getAsInt() );
        assertEquals( "Error downloading attachment; see server log", obj.get( "message" ).getAsString(),
                "an internal exception message must not reach the client" );
    }

    @Test
    void testRenameInternalErrorReturns500() throws Exception {
        final AttachmentManager throwing = Mockito.mock( AttachmentManager.class );
        Mockito.doThrow( new RuntimeException( "rename boom" ) )
                .when( throwing ).getAttachmentInfo( "RestAttachPage/old.txt" );
        engine.setManager( AttachmentManager.class, throwing );

        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/attachments/RestAttachPage/old.txt" );
        Mockito.doReturn( "/RestAttachPage/old.txt" ).when( request ).getPathInfo();
        Mockito.doReturn( new java.io.BufferedReader( new java.io.StringReader( "{\"newName\":\"new.txt\"}" ) ) )
                .when( request ).getReader();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doPut( request, response );

        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 500, obj.get( "status" ).getAsInt() );
        assertEquals( "Error renaming attachment; see server log", obj.get( "message" ).getAsString(),
                "an internal exception message must not reach the client" );
    }

    // ----- Upload tests (anonymous lacks "upload"; bypass permission via spy,
    //       matching PageResourceTest's doPostAsAuthenticated convention — JAAS
    //       role-based authorization is not exercisable from wikantik-rest tests) -----

    private Part mockFilePart( final String submittedFileName, final byte[] content ) throws Exception {
        final Part part = Mockito.mock( Part.class );
        Mockito.doReturn( submittedFileName ).when( part ).getSubmittedFileName();
        Mockito.doReturn( new ByteArrayInputStream( content ) ).when( part ).getInputStream();
        Mockito.doReturn( (long) content.length ).when( part ).getSize();
        return part;
    }

    private String doUploadAsAuthenticated( final String pageName, final Part filePart, final String namePart,
                                             final String contentType ) throws Exception {
        final AttachmentResource spy = Mockito.spy( servlet );
        Mockito.doReturn( true ).when( spy ).checkPagePermission(
                Mockito.any(), Mockito.any(), Mockito.anyString(), Mockito.anyString() );

        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/attachments/" + pageName );
        Mockito.doReturn( "/" + pageName ).when( request ).getPathInfo();
        Mockito.doReturn( contentType ).when( request ).getContentType();
        if ( filePart != null ) {
            Mockito.doReturn( filePart ).when( request ).getPart( "file" );
        }
        Mockito.doReturn( namePart ).when( request ).getParameter( "name" );

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        spy.doPost( request, response );
        return sw.toString();
    }

    @Test
    void testUploadSuccessUsesOriginalFileNameWhenNameFieldAbsent() throws Exception {
        final Part filePart = mockFilePart( "photo.jpg", "binary-ish".getBytes( StandardCharsets.UTF_8 ) );

        final JsonObject obj = gson.fromJson(
                doUploadAsAuthenticated( "RestAttachPage", filePart, null, "multipart/form-data; boundary=x" ),
                JsonObject.class );

        assertFalse( obj.has( "error" ), "Upload should succeed, got: " + obj );
        assertTrue( obj.get( "success" ).getAsBoolean() );
        assertEquals( "RestAttachPage", obj.get( "page" ).getAsString() );
        assertEquals( "photo.jpg", obj.get( "fileName" ).getAsString() );
        assertEquals( 10, obj.get( "size" ).getAsInt() );

        final AttachmentManager am = engine.getManager( AttachmentManager.class );
        assertNotNull( am.getAttachmentInfo( "RestAttachPage/photo.jpg" ),
                "Attachment should actually be persisted" );
    }

    @Test
    void testUploadSuccessUsesExplicitNameFieldWhenExtensionMatches() throws Exception {
        final Part filePart = mockFilePart( "original.txt", "hello".getBytes( StandardCharsets.UTF_8 ) );

        final JsonObject obj = gson.fromJson(
                doUploadAsAuthenticated( "RestAttachPage", filePart, "renamed-upload.txt",
                        "multipart/form-data; boundary=x" ),
                JsonObject.class );

        assertFalse( obj.has( "error" ), "Upload should succeed, got: " + obj );
        assertEquals( "renamed-upload.txt", obj.get( "fileName" ).getAsString() );
    }

    @Test
    void testUploadRejectsInvalidNameField() throws Exception {
        final Part filePart = mockFilePart( "original.txt", "hello".getBytes( StandardCharsets.UTF_8 ) );

        final JsonObject obj = gson.fromJson(
                doUploadAsAuthenticated( "RestAttachPage", filePart, "bad name!.txt",
                        "multipart/form-data; boundary=x" ),
                JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
        assertTrue( obj.get( "message" ).getAsString().contains( "Invalid attachment name" ) );
    }

    @Test
    void testUploadRejectsExtensionMismatchBetweenFileAndNameField() throws Exception {
        final Part filePart = mockFilePart( "original.txt", "hello".getBytes( StandardCharsets.UTF_8 ) );

        final JsonObject obj = gson.fromJson(
                doUploadAsAuthenticated( "RestAttachPage", filePart, "renamed.pdf",
                        "multipart/form-data; boundary=x" ),
                JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
        assertTrue( obj.get( "message" ).getAsString().contains( "Extension mismatch" ) );
    }

    @Test
    void testUploadMissingFilePartReturns400() throws Exception {
        final JsonObject obj = gson.fromJson(
                doUploadAsAuthenticated( "RestAttachPage", null, null, "multipart/form-data; boundary=x" ),
                JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
        assertEquals( "File part 'file' is required", obj.get( "message" ).getAsString() );
    }

    @Test
    void testUploadBlankSubmittedFileNameReturns400() throws Exception {
        final Part filePart = mockFilePart( "   ", "hello".getBytes( StandardCharsets.UTF_8 ) );

        final JsonObject obj = gson.fromJson(
                doUploadAsAuthenticated( "RestAttachPage", filePart, null, "multipart/form-data; boundary=x" ),
                JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 400, obj.get( "status" ).getAsInt() );
        assertEquals( "File name is required", obj.get( "message" ).getAsString() );
    }

    @Test
    void testUploadNonMultipartContentTypeReturns415() throws Exception {
        final JsonObject obj = gson.fromJson(
                doUploadAsAuthenticated( "RestAttachPage", null, null, "application/json" ),
                JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 415, obj.get( "status" ).getAsInt() );
        assertEquals( "Attachment upload requires a multipart/form-data request",
                obj.get( "message" ).getAsString() );
    }

    @Test
    void testUploadInternalErrorReturns500() throws Exception {
        final AttachmentManager throwing = Mockito.mock( AttachmentManager.class );
        Mockito.doThrow( new java.io.IOException( "disk full" ) )
                .when( throwing ).storeAttachment( Mockito.any(), Mockito.any( java.io.InputStream.class ) );
        engine.setManager( AttachmentManager.class, throwing );

        final Part filePart = mockFilePart( "original.txt", "hello".getBytes( StandardCharsets.UTF_8 ) );

        final JsonObject obj = gson.fromJson(
                doUploadAsAuthenticated( "RestAttachPage", filePart, null, "multipart/form-data; boundary=x" ),
                JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 500, obj.get( "status" ).getAsInt() );
        assertEquals( "Error uploading attachment; see server log", obj.get( "message" ).getAsString(),
                "an internal exception message must not reach the client" );
    }

    @Test
    void forbiddenExtensionIs415AndNothingStored() throws Exception {
        engine.getWikiProperties().setProperty( "wikantik.attachment.forbidden", ".exe" );
        try {
            final Part filePart = mockFilePart( "tool.exe", "MZ".getBytes( StandardCharsets.UTF_8 ) );
            final JsonObject obj = gson.fromJson(
                    doUploadAsAuthenticated( "RestAttachPage", filePart, null, "multipart/form-data; boundary=x" ),
                    JsonObject.class );
            assertEquals( 415, obj.get( "status" ).getAsInt(), obj.toString() );
            assertTrue( obj.get( "message" ).getAsString().contains( ".exe" ) );
            assertNull( engine.getManager( AttachmentManager.class ).getAttachmentInfo( "RestAttachPage/tool.exe" ),
                    "a rejected upload must not be stored" );
        } finally {
            engine.getWikiProperties().remove( "wikantik.attachment.forbidden" );
        }
    }

    @Test
    void extensionlessUploadRejectedWithSensibleMessage() throws Exception {
        engine.getWikiProperties().setProperty( "wikantik.attachment.allowed", ".png" );
        try {
            final Part filePart = mockFilePart( "README", "x".getBytes( StandardCharsets.UTF_8 ) );
            final JsonObject obj = gson.fromJson(
                    doUploadAsAuthenticated( "RestAttachPage", filePart, null, "multipart/form-data; boundary=x" ),
                    JsonObject.class );
            assertEquals( 415, obj.get( "status" ).getAsInt(), obj.toString() );
            assertEquals( "Files without an extension may not be uploaded to this wiki", obj.get( "message" ).getAsString() );
        } finally {
            engine.getWikiProperties().remove( "wikantik.attachment.allowed" );
        }
    }

    @Test
    void oversizeUploadIs413() throws Exception {
        engine.getWikiProperties().setProperty( "wikantik.attachment.maxsize", "10" );
        try {
            final Part filePart = mockFilePart( "big.txt", "12345678901".getBytes( StandardCharsets.UTF_8 ) );
            final JsonObject obj = gson.fromJson(
                    doUploadAsAuthenticated( "RestAttachPage", filePart, null, "multipart/form-data; boundary=x" ),
                    JsonObject.class );
            assertEquals( 413, obj.get( "status" ).getAsInt(), obj.toString() );
            assertTrue( obj.get( "message" ).getAsString().contains( "10 bytes" ) );
            assertNull( engine.getManager( AttachmentManager.class ).getAttachmentInfo( "RestAttachPage/big.txt" ) );
        } finally {
            engine.getWikiProperties().remove( "wikantik.attachment.maxsize" );
        }
    }

    @Test
    void uploadAtExactlyTheSizeLimitIsAccepted() throws Exception {
        engine.getWikiProperties().setProperty( "wikantik.attachment.maxsize", "10" );
        try {
            final Part filePart = mockFilePart( "edge.txt", "1234567890".getBytes( StandardCharsets.UTF_8 ) );
            final JsonObject obj = gson.fromJson(
                    doUploadAsAuthenticated( "RestAttachPage", filePart, null, "multipart/form-data; boundary=x" ),
                    JsonObject.class );
            assertTrue( obj.get( "success" ).getAsBoolean(), obj.toString() );
        } finally {
            engine.getWikiProperties().remove( "wikantik.attachment.maxsize" );
        }
    }

    @Test
    void anAdministratorIsExemptFromTheUploadSizeAndTypePolicy() throws Exception {
        engine.getWikiProperties().setProperty( "wikantik.attachment.maxsize", "10" );
        try {
            final HttpServletRequest login = HttpMockFactory.createHttpRequest();
            final com.wikantik.api.core.Session session = com.wikantik.WikiSession.getWikiSession( engine, login );
            engine.getManager( com.wikantik.auth.AuthenticationManager.class )
                  .login( session, login, com.wikantik.auth.Users.ADMIN, com.wikantik.auth.Users.ADMIN_PASS );

            final Part filePart = mockFilePart( "adminbig.txt", "12345678901234567890".getBytes( StandardCharsets.UTF_8 ) );
            final JsonObject obj = gson.fromJson(
                    doUploadAsAuthenticated( "RestAttachPage", filePart, null, "multipart/form-data; boundary=x" ),
                    JsonObject.class );

            assertTrue( obj.get( "success" ).getAsBoolean(), "admin is exempt from the 10-byte limit: " + obj );
            assertNotNull( engine.getManager( AttachmentManager.class ).getAttachmentInfo( "RestAttachPage/adminbig.txt" ) );
        } finally {
            engine.getWikiProperties().remove( "wikantik.attachment.maxsize" );
            anonymizeMockSession();
        }
    }

    @Test
    void aSingleSegmentPathIsAFileNameOnlyWhenItHasADot() {
        assertArrayEquals( new String[] { null, "logo.png" }, AttachmentResource.parseAttachmentPath( "logo.png" ) );
        assertArrayEquals( new String[] { "SomePage", null }, AttachmentResource.parseAttachmentPath( "SomePage" ) );
        assertArrayEquals( new String[] { "", "x.png" }, AttachmentResource.parseAttachmentPath( "/x.png" ) );
        assertArrayEquals( new String[] { "Dir.v2/Page", null }, AttachmentResource.parseAttachmentPath( "Dir.v2/Page" ),
                "a dot in an earlier segment does not make the last one a file" );
    }

    // ----- Delete tests (anonymous lacks "delete"; bypass permission via spy) -----

    private String doDeleteAsAuthenticated( final String path ) throws Exception {
        final AttachmentResource spy = Mockito.spy( servlet );
        Mockito.doReturn( true ).when( spy ).checkPagePermission(
                Mockito.any(), Mockito.any(), Mockito.anyString(), Mockito.anyString() );

        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/attachments/" + path );
        Mockito.doReturn( "/" + path ).when( request ).getPathInfo();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        spy.doDelete( request, response );
        return sw.toString();
    }

    @Test
    void testDeleteSuccessRemovesAttachment() throws Exception {
        final AttachmentManager am = engine.getManager( AttachmentManager.class );
        am.storeAttachment(
                Wiki.contents().attachment( engine, "RestAttachPage", "toDelete.txt" ),
                new ByteArrayInputStream( "bye".getBytes( StandardCharsets.UTF_8 ) ) );

        final JsonObject obj = gson.fromJson(
                doDeleteAsAuthenticated( "RestAttachPage/toDelete.txt" ), JsonObject.class );

        assertFalse( obj.has( "error" ), "Delete should succeed, got: " + obj );
        assertTrue( obj.get( "success" ).getAsBoolean() );
        assertEquals( "RestAttachPage", obj.get( "page" ).getAsString() );
        assertEquals( "toDelete.txt", obj.get( "fileName" ).getAsString() );
        assertNull( am.getAttachmentInfo( "RestAttachPage/toDelete.txt" ),
                "Attachment should actually be gone" );
    }

    @Test
    void testDeleteInternalErrorReturns500() throws Exception {
        final AttachmentManager throwing = Mockito.mock( AttachmentManager.class );
        final Attachment existing = Mockito.mock( Attachment.class );
        Mockito.doReturn( existing ).when( throwing ).getAttachmentInfo( "RestAttachPage/boom.txt" );
        Mockito.doThrow( new RuntimeException( "delete boom" ) ).when( throwing ).deleteAttachment( existing );
        engine.setManager( AttachmentManager.class, throwing );

        final JsonObject obj = gson.fromJson(
                doDeleteAsAuthenticated( "RestAttachPage/boom.txt" ), JsonObject.class );

        assertTrue( obj.get( "error" ).getAsBoolean() );
        assertEquals( 500, obj.get( "status" ).getAsInt() );
        assertEquals( "Error deleting attachment; see server log", obj.get( "message" ).getAsString(),
                "an internal exception message must not reach the client" );
    }

    // ----- API-key (bearer) requests: authority comes from the key's scope, never from the (guest) session -----

    private static ApiKeyService.Record keyRecord( final ApiKeyService.Scope scope ) {
        return new ApiKeyService.Record( 42, "hash", "keyowner", "label", scope, java.time.Instant.now(), "admin",
                null, null, null, false );
    }

    private HttpServletRequest keyRequest( final String method, final String path, final ApiKeyService.Record record,
                                           final Part filePart ) throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/attachments/" + path );
        Mockito.doReturn( "/" + path ).when( request ).getPathInfo();
        Mockito.doReturn( ApiKeyPrincipalRequest.AUTH_TYPE ).when( request ).getAuthType();
        Mockito.doReturn( record ).when( request ).getAttribute( ApiKeyPrincipalRequest.ATTR_API_KEY_RECORD );
        if ( filePart != null ) {
            Mockito.doReturn( "multipart/form-data; boundary=x" ).when( request ).getContentType();
            Mockito.doReturn( filePart ).when( request ).getPart( "file" );
        }
        return request;
    }

    private JsonObject keyUpload( final String page, final ApiKeyService.Record record, final String fileName,
                                  final byte[] content ) throws Exception {
        final HttpServletRequest request = keyRequest( "POST", page, record, mockFilePart( fileName, content ) );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        servlet.doPost( request, response );
        return gson.fromJson( sw.toString(), JsonObject.class );
    }

    @Test
    void adminKeyUploadsToAPageWhoseAclDeniesGuestsAndIsAttributedToTheKeyOwner() throws Exception {
        engine.saveText( "RestKeyAclPage", "[{ALLOW view Admin}]\n[{ALLOW edit Admin}]\n[{ALLOW upload Admin}]\nsecret" );
        anonymizeMockSession(); // saveText logs the shared mock session in as admin
        // precondition: the guest session really is denied
        final JsonObject denied = gson.fromJson( doUploadAnonymous( "RestKeyAclPage" ), JsonObject.class );
        assertEquals( 403, denied.get( "status" ).getAsInt() );

        final JsonObject obj = keyUpload( "RestKeyAclPage", keyRecord( ApiKeyService.Scope.MCP_ADMIN ),
                "key.txt", "by key".getBytes( StandardCharsets.UTF_8 ) );

        assertFalse( obj.has( "error" ), obj.toString() );
        assertTrue( obj.get( "success" ).getAsBoolean() );
        final Attachment stored = engine.getManager( AttachmentManager.class )
                .getAttachmentInfo( "RestKeyAclPage/key.txt" );
        assertNotNull( stored );
        assertEquals( "keyowner", stored.getAuthor() );
    }

    private String doUploadAnonymous( final String page ) throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/attachments/" + page );
        Mockito.doReturn( "/" + page ).when( request ).getPathInfo();
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        servlet.doPost( request, response );
        return sw.toString();
    }

    @Test
    void keyUploadToASystemPageIs403WithReason() throws Exception {
        engine.saveText( "RestSysPage", "system-ish" );
        anonymizeMockSession();
        final AttachmentResource spy = Mockito.spy( servlet );
        Mockito.doReturn( true ).when( spy ).isSystemPage( "RestSysPage" );
        final HttpServletRequest request = keyRequest( "POST", "RestSysPage",
                keyRecord( ApiKeyService.Scope.MCP_ADMIN ), mockFilePart( "x.txt", "x".getBytes( StandardCharsets.UTF_8 ) ) );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        spy.doPost( request, response );
        final JsonObject obj = gson.fromJson( sw.toString(), JsonObject.class );
        assertEquals( 403, obj.get( "status" ).getAsInt(), obj.toString() );
        assertTrue( obj.get( "message" ).getAsString().toLowerCase().contains( "system page" ), obj.toString() );
        assertNull( engine.getManager( AttachmentManager.class ).getAttachmentInfo( "RestSysPage/x.txt" ) );
    }

    @Test
    void keyUploadToAMissingPageIs404() throws Exception {
        final JsonObject obj = keyUpload( "NoSuchPageForKeyUpload", keyRecord( ApiKeyService.Scope.MCP_ADMIN ),
                "x.txt", "x".getBytes( StandardCharsets.UTF_8 ) );
        assertEquals( 404, obj.get( "status" ).getAsInt(), obj.toString() );
        assertTrue( obj.get( "message" ).getAsString().contains( "Page not found: NoSuchPageForKeyUpload" ) );
    }

    @Test
    void keyUploadStillObeysTheUploadPolicyBecauseTheKeySessionIsAGuest() throws Exception {
        engine.getWikiProperties().setProperty( "wikantik.attachment.forbidden", ".exe" );
        try {
            final JsonObject obj = keyUpload( "RestAttachPage", keyRecord( ApiKeyService.Scope.MCP_ADMIN ),
                    "tool.exe", "MZ".getBytes( StandardCharsets.UTF_8 ) );
            assertEquals( 415, obj.get( "status" ).getAsInt(), obj.toString() );
            assertNull( engine.getManager( AttachmentManager.class ).getAttachmentInfo( "RestAttachPage/tool.exe" ) );
        } finally {
            engine.getWikiProperties().remove( "wikantik.attachment.forbidden" );
        }
    }

    @Test
    void aKeyWithoutAdminScopeGetsNoSpecialAuthority() throws Exception {
        final JsonObject obj = keyUpload( "RestAttachPage", keyRecord( ApiKeyService.Scope.MCP_READ ), "k.txt",
                "x".getBytes( StandardCharsets.UTF_8 ) );
        assertEquals( 403, obj.get( "status" ).getAsInt(), obj.toString() );
    }

    @Test
    void keyRenameAndDeleteWork() throws Exception {
        final AttachmentManager am = engine.getManager( AttachmentManager.class );
        am.storeAttachment( Wiki.contents().attachment( engine, "RestAttachPage", "old.txt" ),
                new ByteArrayInputStream( "data".getBytes( StandardCharsets.UTF_8 ) ) );
        final ApiKeyService.Record rec = keyRecord( ApiKeyService.Scope.ALL );

        final HttpServletRequest put = keyRequest( "PUT", "RestAttachPage/old.txt", rec, null );
        Mockito.doReturn( new java.io.BufferedReader( new java.io.StringReader( "{\"newName\":\"new.txt\"}" ) ) )
                .when( put ).getReader();
        Mockito.doReturn( "application/json" ).when( put ).getContentType();
        final HttpServletResponse r1 = HttpMockFactory.createHttpResponse();
        final StringWriter sw1 = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw1 ) ).when( r1 ).getWriter();
        servlet.doPut( put, r1 );
        assertTrue( gson.fromJson( sw1.toString(), JsonObject.class ).get( "success" ).getAsBoolean(), sw1.toString() );
        assertNull( am.getAttachmentInfo( "RestAttachPage/old.txt" ) );
        assertEquals( "keyowner", am.getAttachmentInfo( "RestAttachPage/new.txt" ).getAuthor() );

        final HttpServletRequest del = keyRequest( "DELETE", "RestAttachPage/new.txt", rec, null );
        final HttpServletResponse r2 = HttpMockFactory.createHttpResponse();
        final StringWriter sw2 = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw2 ) ).when( r2 ).getWriter();
        servlet.doDelete( del, r2 );
        assertTrue( gson.fromJson( sw2.toString(), JsonObject.class ).get( "success" ).getAsBoolean(), sw2.toString() );
        assertNull( am.getAttachmentInfo( "RestAttachPage/new.txt" ) );
    }

    // ----- Key writes: exact canonical page spelling, real system-page registry -----

    private JsonObject keyCall( final String method, final String path, final ApiKeyService.Record rec,
                                final String jsonBody, final Part part ) throws Exception {
        final HttpServletRequest request = keyRequest( method, path, rec, part );
        if ( jsonBody != null ) {
            Mockito.doReturn( new java.io.BufferedReader( new java.io.StringReader( jsonBody ) ) )
                    .when( request ).getReader();
            Mockito.doReturn( "application/json" ).when( request ).getContentType();
        }
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();
        switch ( method ) {
            case "DELETE" -> servlet.doDelete( request, response );
            case "PUT" -> servlet.doPut( request, response );
            default -> servlet.doPost( request, response );
        }
        return gson.fromJson( sw.toString(), JsonObject.class );
    }

    private void store( final String page, final String file ) throws Exception {
        engine.getManager( AttachmentManager.class ).storeAttachment(
                Wiki.contents().attachment( engine, page, file ),
                new ByteArrayInputStream( "data".getBytes( StandardCharsets.UTF_8 ) ) );
    }

    private boolean present( final String page, final String file ) throws Exception {
        return engine.getManager( AttachmentManager.class ).getAttachmentInfo( page + "/" + file ) != null;
    }

    private static boolean refused( final JsonObject obj ) {
        return obj != null && obj.has( "status" ) && ( obj.get( "status" ).getAsInt() == 404
                || obj.get( "status" ).getAsInt() == 403 );
    }

    @Test
    void realSystemPageIsRefusedForKeyWritesUnderItsExactName() throws Exception {
        store( "RestRealSysPage", "sys.txt" );
        final JsonObject obj = keyCall( "DELETE", "RestRealSysPage/sys.txt",
                keyRecord( ApiKeyService.Scope.MCP_ADMIN ), null, null );
        assertEquals( 403, obj.get( "status" ).getAsInt(), obj.toString() );
        assertTrue( present( "RestRealSysPage", "sys.txt" ) );
        engine.getManager( AttachmentManager.class ).deleteAttachment(
                engine.getManager( AttachmentManager.class ).getAttachmentInfo( "RestRealSysPage/sys.txt" ) );
    }

    @Test
    void keyDeleteUnderLowercaseSpellingOfARealSystemPageIsRefused() throws Exception {
        store( "RestRealSysPage", "sys.txt" );
        try {
            final JsonObject obj = keyCall( "DELETE", "restRealSysPage/sys.txt",
                    keyRecord( ApiKeyService.Scope.MCP_ADMIN ), null, null );
            assertTrue( refused( obj ), obj.toString() );
            assertTrue( present( "RestRealSysPage", "sys.txt" ), "system page attachment must survive" );
        } finally {
            engine.getManager( AttachmentManager.class ).deleteAttachment(
                    engine.getManager( AttachmentManager.class ).getAttachmentInfo( "RestRealSysPage/sys.txt" ) );
        }
    }

    @Test
    void keyDeleteUnderSplitSpellingOfARealSystemPageIsRefused() throws Exception {
        store( "RestRealSysPage", "sys.txt" );
        try {
            final JsonObject obj = keyCall( "DELETE", "Rest/Real/SysPage/sys.txt",
                    keyRecord( ApiKeyService.Scope.MCP_ADMIN ), null, null );
            // The shared service rejects a separator in the page name outright (400), before any lookup.
            assertEquals( 400, obj.get( "status" ).getAsInt(), obj.toString() );
            assertTrue( present( "RestRealSysPage", "sys.txt" ), "system page attachment must survive" );
        } finally {
            engine.getManager( AttachmentManager.class ).deleteAttachment(
                    engine.getManager( AttachmentManager.class ).getAttachmentInfo( "RestRealSysPage/sys.txt" ) );
        }
    }

    @Test
    void keyDeleteUnderLowercaseSpellingOfANormalPageIsRefusedAndAttachmentSurvives() throws Exception {
        store( "RestAttachPage", "keep.txt" );
        final JsonObject obj = keyCall( "DELETE", "restAttachPage/keep.txt",
                keyRecord( ApiKeyService.Scope.MCP_ADMIN ), null, null );
        assertEquals( 404, obj.get( "status" ).getAsInt(), obj.toString() );
        assertTrue( present( "RestAttachPage", "keep.txt" ) );
    }

    @Test
    void keyRenameUnderLowercaseSpellingIsRefusedAndStoresNothing() throws Exception {
        store( "RestAttachPage", "keep.txt" );
        final JsonObject obj = keyCall( "PUT", "restAttachPage/keep.txt",
                keyRecord( ApiKeyService.Scope.MCP_ADMIN ), "{\"newName\":\"moved.txt\"}", null );
        assertEquals( 404, obj.get( "status" ).getAsInt(), obj.toString() );
        assertTrue( present( "RestAttachPage", "keep.txt" ) );
        assertFalse( present( "RestAttachPage", "moved.txt" ) );
        assertFalse( present( "restAttachPage", "moved.txt" ) );
    }

    @Test
    void keyRenameUnderSplitSpellingOfARealSystemPageIsRefused() throws Exception {
        store( "RestRealSysPage", "sys.txt" );
        try {
            final JsonObject obj = keyCall( "PUT", "Rest/Real/SysPage/sys.txt",
                    keyRecord( ApiKeyService.Scope.MCP_ADMIN ), "{\"newName\":\"moved.txt\"}", null );
            // The shared service rejects a separator in the page name outright (400), before any lookup.
            assertEquals( 400, obj.get( "status" ).getAsInt(), obj.toString() );
            assertTrue( present( "RestRealSysPage", "sys.txt" ) );
            assertFalse( present( "RestRealSysPage", "moved.txt" ) );
        } finally {
            engine.getManager( AttachmentManager.class ).deleteAttachment(
                    engine.getManager( AttachmentManager.class ).getAttachmentInfo( "RestRealSysPage/sys.txt" ) );
        }
    }

    @Test
    void keyUploadUnderLowercaseSpellingOfAnExistingPageIs404() throws Exception {
        final JsonObject obj = keyCall( "POST", "restAttachPage", keyRecord( ApiKeyService.Scope.MCP_ADMIN ), null,
                mockFilePart( "low.txt", "x".getBytes( StandardCharsets.UTF_8 ) ) );
        assertEquals( 404, obj.get( "status" ).getAsInt(), obj.toString() );
        assertFalse( present( "RestAttachPage", "low.txt" ) );
    }

    // ----- Helper methods -----

    private String doGet( final String path ) throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/attachments/" + path );
        Mockito.doReturn( "/" + path ).when( request ).getPathInfo();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doGet( request, response );
        return sw.toString();
    }

    private String doDelete( final String path ) throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest( "/api/attachments/" + path );
        Mockito.doReturn( "/" + path ).when( request ).getPathInfo();

        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( response ).getWriter();

        servlet.doDelete( request, response );
        return sw.toString();
    }

}
