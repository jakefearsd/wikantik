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

import com.google.gson.JsonObject;
import com.wikantik.api.content.ContentValidationException;
import com.wikantik.api.content.ContentWarningSink;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.core.Session;
import com.wikantik.api.exceptions.AccessRuleShapeException;
import com.wikantik.api.exceptions.FrontmatterValidationException;
import com.wikantik.api.exceptions.WikiException;
import com.wikantik.api.frontmatter.schema.FieldViolation;
import com.wikantik.api.frontmatter.schema.FrontmatterWarningSink;
import com.wikantik.api.frontmatter.schema.Severity;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.pages.PageSaveHelper;
import com.wikantik.api.pages.SaveOptions;
import com.wikantik.api.pages.SavedButPostSaveFailedException;
import com.wikantik.api.pages.VersionConflictException;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.api.spi.Wiki;
import com.wikantik.attestation.SaveApproval;
import com.wikantik.auth.AuthorKeys;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * {@code PUT} (create or replace) of {@code /api/pages/{name}} ({@code PATCH}: {@link PagePatchHandler}), with the save-side
 * validation limits and the 422/409/500 error ladder. The error-body shapes other save surfaces (blocks,
 * collab publish) reuse live in {@link PageSaveErrors}. Lives outside {@link PageResource} to keep that
 * controller's complexity in check.
 */
final class PageSaveHandler {

    private static final Logger LOG = LogManager.getLogger( PageSaveHandler.class );
    private static final AtomicBoolean MAX_PAGE_BYTES_WARNED = new AtomicBoolean();

    private final RestServletBase servlet;

    PageSaveHandler( final RestServletBase servlet ) {
        this.servlet = servlet;
    }

    /**
     * D21: characters never permitted in a wiki page name. Colons, slashes, and
     * backslashes can resolve onto unintended filesystem paths or cluster ids; control
     * chars indicate header injection or copy-paste artefacts.
     */
    static boolean isInvalidPageName( final String name ) {
        if ( name == null || name.isEmpty() || name.length() > PageApiLimits.MAX_PAGE_NAME_LENGTH ) {
            return true;
        }
        for ( int i = 0; i < name.length(); i++ ) {
            final char c = name.charAt( i );
            if ( c == ':' || c == '\\' || c == '/' || c < 0x20 || c == 0x7F ) {
                return true;
            }
        }
        return false;
    }

    /** {@code PUT}: creates or replaces the page; checks, in order, name, edit permission, body, size, version. */
    void handlePut( final HttpServletRequest request, final HttpServletResponse response )
            throws IOException {

        final String pageName = servlet.requirePathParam( request, response );
        if ( pageName == null ) return;
        // D5/D21: reject pathological page names BEFORE any provider call so the
        // response is a sanitized 400, not a 500 with a leaked filesystem path.
        if ( isInvalidPageName( pageName ) ) {
            servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST,
                    "Page name is invalid: must be 1-" + PageApiLimits.MAX_PAGE_NAME_LENGTH
                            + " characters and must not contain ':', '/', '\\', or control chars." );
            return;
        }
        if ( !servlet.checkPagePermission( request, response, pageName, "edit" ) ) return;

        LOG.debug( "PUT page: {}", pageName );

        final JsonObject body = servlet.parseJsonBody( request, response );
        if ( body == null ) return;

        final String content = acceptableContent( body, response );
        if ( content == null ) return;

        final int expectedVersion = servlet.getJsonInt( body, "expectedVersion", -1 );
        if ( putPreconditionRefused( body, response, expectedVersion ) ) return;

        final SaveOptions.Builder optionsBuilder = putOptions( body, expectedVersion );
        final String author = servlet.getJsonString( body, "author" );
        try {
            saveAndRespond( request, response, pageName, content, optionsBuilder, author );
        } catch ( final ContentValidationException e ) {
            // Math validation produced ERROR-severity violations — the page was not written.
            ContentWarningSink.clear();
            LOG.debug( "Math validation rejected save of {}: {}", pageName, e.getMessage() );
            response.setStatus( 422 );
            servlet.sendJson( response, PageSaveErrors.mathValidationErrorBody( e ) );
        } catch ( final AccessRuleShapeException e ) {
            // The save would add an access rule the wiki cannot read (it would lock the page) — not written.
            // The check runs after every filter, so both sinks hold this save's warnings: clear them, as the siblings do.
            FrontmatterWarningSink.clear();
            ContentWarningSink.clear();
            LOG.debug( "Access-rule shape check rejected save of {}: {}", pageName, e.getMessage() );
            response.setStatus( 422 );
            servlet.sendJson( response, PageSaveErrors.accessRuleShapeErrorBody( e ) );
        } catch ( final FrontmatterValidationException e ) {
            // Schema validation produced ERROR-severity violations — the page was not written.
            // Return the structured, field-addressable violations so the form can map them inline.
            FrontmatterWarningSink.clear();
            LOG.debug( "Frontmatter validation rejected save of {}: {}", pageName, e.getMessage() );
            response.setStatus( 422 );
            servlet.sendJson( response, PageSaveErrors.validationErrorBody( e ) );
        } catch ( final VersionConflictException e ) {
            LOG.debug( "Version conflict saving page {}: {}", pageName, e.getMessage() );
            servlet.sendError( response, HttpServletResponse.SC_CONFLICT, e.getMessage() );
        } catch ( final WikiException | RuntimeException e ) {
            answerSaveFailure( response, pageName, e );
        }
    }

    /** Answers 400 and returns true when the PUT body's lock, metadata or strict-mode requirements are not met. */
    private boolean putPreconditionRefused( final JsonObject body, final HttpServletResponse response,
                                            final int expectedVersion ) throws IOException {
        // P10: a present-but-malformed lock must not silently disable optimistic locking. -1 is the "none" sentinel.
        if ( RestJson.isMalformedInt( body, "expectedVersion" ) || expectedVersion < -1
                || RestJson.isMalformedString( body, "expectedContentHash" ) ) {
            servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST,
                    "expectedVersion must be a non-negative integer and expectedContentHash a string when present." );
            return true;
        }
        final String metadataProblem = PageMetadataInput.problem( body );
        if ( metadataProblem != null || RestJson.isMalformedBoolean( body, "replaceMetadata" ) ) {
            servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST,
                    metadataProblem != null ? metadataProblem : "replaceMetadata must be a boolean." );
            return true;
        }
        // D20: optional strict mode — refuse a PUT that doesn't carry expectedVersion.
        if ( expectedVersion < 0 && isExpectedVersionRequired( servlet.getEngine() ) ) {
            servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST,
                    "expectedVersion is required when " + PageApiLimits.PROP_REQUIRE_EXPECTED_VERSION
                            + " is true. Pass the version returned by the prior GET to confirm "
                            + "you are not silently overwriting a concurrent update." );
            return true;
        }
        return false;
    }

    /** The 5xx answer for a save that failed unexpectedly: 503 for a write-guard refusal, else a sanitized 500. */
    private void answerSaveFailure( final HttpServletResponse response, final String pageName, final Exception e )
            throws IOException {
        if ( HaRoleFilter.answerIfWriteRefused( response, e, "Save of page " + pageName ) ) {
            return;
        }
        if ( e instanceof WikiException we ) {
            // D5: do not leak the underlying provider message verbatim — a deep IOException
            // may carry an absolute filesystem path. Log the real cause server-side; return
            // a sanitized message to the client.
            LOG.error( "Error saving page {}: {}", pageName, e.getMessage(), e );
            servlet.sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    PageSaveErrors.sanitizeSaveErrorMessage( we ) );
        } else {
            LOG.error( "Unexpected error saving page {}: {}", pageName, e.getMessage(), e );
            servlet.sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    "Error saving page: internal server error." );
        }
    }

    /**
     * The body's page text, or {@code null} after answering 400 (empty) or 413 (over the configured limit). An empty
     * text is refused up front: {@code PageManager.saveText("")} does not persist a page, so the caller would NPE on
     * {@code getVersion()}. The size limit (D22) is enforced before persistence.
     */
    private String acceptableContent( final JsonObject body, final HttpServletResponse response ) throws IOException {
        final String contentRaw = servlet.getJsonString( body, "content" );
        final String content = contentRaw != null ? contentRaw : "";
        if ( content.isEmpty() ) {
            servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST, "Page content must not be empty" );
            return null;
        }
        final int maxBytes = parseMaxPageBytes( servlet.getEngine() );
        final int actualBytes = content.getBytes( java.nio.charset.StandardCharsets.UTF_8 ).length;
        if ( actualBytes > maxBytes ) {
            servlet.sendError( response, 413,
                    "Page body is " + actualBytes + " bytes; limit is " + maxBytes
                            + " bytes (configurable via " + PageApiLimits.PROP_MAX_PAGE_BYTES + ")." );
            return null;
        }
        return content;
    }

    /** The save options a PUT body asks for, without the author (resolved per request). */
    private SaveOptions.Builder putOptions( final JsonObject body, final int expectedVersion ) {
        final SaveOptions.Builder optionsBuilder = SaveOptions.builder()
                .changeNote( servlet.getJsonString( body, "changeNote" ) )
                .expectedVersion( expectedVersion )
                .expectedContentHash( servlet.getJsonString( body, "expectedContentHash" ) );
        if ( body.has( "metadata" ) ) {
            @SuppressWarnings( "unchecked" )
            final Map< String, Object > metadata = RestServletBase.GSON.fromJson( body.get( "metadata" ), Map.class );
            if ( metadata != null ) {
                optionsBuilder.metadata( metadata );
                // The structured editor owns the full metadata object, so it sends replaceMetadata=true
                // to get replace (not merge) semantics — a field removed in the form is actually removed.
                if ( body.has( "replaceMetadata" ) && body.get( "replaceMetadata" ).getAsBoolean() ) {
                    optionsBuilder.replaceMetadata( true );
                }
            }
        }
        final String markupSyntax = servlet.getJsonString( body, "markupSyntax" );
        if ( markupSyntax != null ) {
            optionsBuilder.markupSyntax( markupSyntax );
        }
        return optionsBuilder;
    }

    /** Saves the page and answers the outcome; any failure propagates to {@link #handlePut}'s error ladder. */
    private void saveAndRespond( final HttpServletRequest request, final HttpServletResponse response,
                                 final String pageName, final String content, final SaveOptions.Builder optionsBuilder,
                                 final String bodyAuthor ) throws WikiException, IOException {
        final Engine engine = servlet.getEngine();

        // Resolve the author: when the session is authenticated, the session's LOGIN is authoritative
        // (ignore any caller-supplied body author to prevent spoofing). Fall back to the body author
        // only for the unauthenticated/headless case.
        final Session wikiSession = Wiki.session().find( engine, request );
        optionsBuilder.author( wikiSession.isAuthenticated() ? AuthorKeys.authorKeyFor( wikiSession ) : bodyAuthor );

        final PageManager pm = servlet.getSubsystems().page().pages();
        final PageSaveHelper helper = new PageSaveHelper( engine, pm );
        // Clear any stale warnings before the save; the SchemaValidationPageFilter stashes this
        // request's frontmatter warnings on the sink during saveText for us to return below.
        // Also clear the math-content warning sink.
        FrontmatterWarningSink.clear();
        ContentWarningSink.clear();
        final String before = pm.getPureText( pageName, PageProvider.LATEST_VERSION );
        final Saved outcome = saveReportingPostSaveFailure( helper, pageName, content, optionsBuilder.build() );
        final Page saved = outcome.page();

        // Defence in depth: a save that did not persist (e.g. vetoed by a filter)
        // returns null — surface a clean error rather than NPE on getVersion().
        if ( saved == null ) {
            LOG.warn( "Page save for '{}' did not persist a page (saveText returned null)", pageName );
            servlet.sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Page save did not persist" );
            return;
        }

        final Map< String, Object > result = new LinkedHashMap<>();
        result.put( "success", true );
        result.put( "name", pageName );
        result.put( "version", Math.max( saved.getVersion(), 1 ) );
        final List< FieldViolation > warnings = new ArrayList<>( FrontmatterWarningSink.drain( pageName ) );
        // An edit that started from a reader surface (which shows values) drops the page's {{wiki:...}} tokens: say so.
        final String stored = pm.getPureText( pageName, PageProvider.LATEST_VERSION );
        warnings.addAll( com.wikantik.livevalues.LiveValueLoss.warnings( before, stored ) );
        // Edit permission was checked, so the approval object names the approver (DPA-51).
        final SaveApproval approval = SaveApproval.of( RestApprovals.of( servlet ), pageName, stored );
        warnings.addAll( approval.warnings() );
        result.put( "warnings", withPostSaveWarning( warnings, outcome ) );
        result.put( "mathWarnings", ContentWarningSink.drain() );
        if ( approval.approval() != null ) {
            result.put( "approval", approval.approval() );
        }

        servlet.sendJson( response, result );
    }

    /** A REST save's result: the page stored, and whether its post-save processing failed after it was stored. */
    record Saved( Page page, boolean postSaveFailed ) { }

    /**
     * Saves, answering a save that was stored but whose post-save processing then failed as saved: the page WAS written,
     * so an error would invite a confused retry. The cause is logged here and never sent to the client (D5).
     */
    static Saved saveReportingPostSaveFailure( final PageSaveHelper helper, final String pageName,
                                                       final String text, final SaveOptions options ) throws WikiException {
        try {
            return new Saved( helper.saveText( pageName, text, options ), false );
        } catch ( final SavedButPostSaveFailedException e ) {
            LOG.warn( "Page {} was saved as version {}, but its post-save processing failed; answering it as saved: {}",
                    pageName, e.outcome().version(), e.getCause(), e );
            return new Saved( e.outcome().page(), true );
        }
    }

    /** {@code warnings} plus the generic post-save warning when the save's post-save processing failed. */
    static List< FieldViolation > withPostSaveWarning( final List< FieldViolation > warnings, final Saved outcome ) {
        if ( !outcome.postSaveFailed() ) {
            return warnings;
        }
        final List< FieldViolation > all = new ArrayList<>( warnings );
        all.add( FieldViolation.of( null, Severity.WARNING, PageApiLimits.POST_SAVE_FAILED_CODE, PageApiLimits.POST_SAVE_FAILED_MESSAGE ) );
        return all;
    }

    /** D22: read the configured max-bytes property, falling back to the default. */
    static int parseMaxPageBytes( final Engine engine ) {
        if ( engine == null ) {
            return PageApiLimits.DEFAULT_MAX_PAGE_BYTES;
        }
        final String raw = com.wikantik.core.subsystem.CoreSubsystemBridge.fromLegacyEngine( engine ).properties().asProperties().getProperty( PageApiLimits.PROP_MAX_PAGE_BYTES );
        if ( raw == null || raw.isBlank() ) {
            return PageApiLimits.DEFAULT_MAX_PAGE_BYTES;
        }
        try {
            final int v = Integer.parseInt( raw.trim() );
            return v > 0 ? v : PageApiLimits.DEFAULT_MAX_PAGE_BYTES;
        } catch ( final NumberFormatException nfe ) {
            // Operator typo must be visible, but this runs per request: WARN once, then DEBUG.
            if ( MAX_PAGE_BYTES_WARNED.compareAndSet( false, true ) ) {
                LOG.warn( "Property {} value '{}' is not an integer; using default {}: {}", PageApiLimits.PROP_MAX_PAGE_BYTES, raw, PageApiLimits.DEFAULT_MAX_PAGE_BYTES, nfe.getMessage() );
            } else {
                LOG.debug( "Property {} value '{}' is not an integer; using default {}", PageApiLimits.PROP_MAX_PAGE_BYTES, raw, PageApiLimits.DEFAULT_MAX_PAGE_BYTES );
            }
            return PageApiLimits.DEFAULT_MAX_PAGE_BYTES;
        }
    }

    /** D20: read the strict-mode property; defaults to false. */
    static boolean isExpectedVersionRequired( final Engine engine ) {
        return engine != null && Boolean.parseBoolean(
                com.wikantik.core.subsystem.CoreSubsystemBridge.fromLegacyEngine( engine ).properties().asProperties().getProperty( PageApiLimits.PROP_REQUIRE_EXPECTED_VERSION, "false" ).trim() );
    }
}
