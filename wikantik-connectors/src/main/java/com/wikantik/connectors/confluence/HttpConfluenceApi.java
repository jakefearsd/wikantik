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
package com.wikantik.connectors.confluence;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.wikantik.connectors.http.CappedBodySubscriber;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

/** {@link ConfluenceApi} over the Confluence Cloud v2 REST API (java.net.http + gson, HTTP Basic
 *  email:apiToken). Every request passes {@code EgressGuard}; the client never follows redirects, so a
 *  3xx answer is an error rather than a second hop. Package-private — built by {@link HttpConfluenceApiFactory} (tests construct it
 *  directly with a localhost base). Secret hygiene: the token lives only in the Authorization
 *  header — never in URLs, exception messages, or logs. */
final class HttpConfluenceApi implements ConfluenceApi {

    private static final Logger LOG = LogManager.getLogger( HttpConfluenceApi.class );

    static final int MAX_BODY_BYTES = 10 * 1024 * 1024;
    private static final Duration TIMEOUT = Duration.ofSeconds( 20 );

    private final String baseUrl;
    private final String spaceKey;
    private final String authHeader;
    private final HttpClient client;

    HttpConfluenceApi( final String baseUrl, final String spaceKey, final String email, final String apiToken ) {
        this.baseUrl = baseUrl;
        this.spaceKey = spaceKey;
        this.authHeader = "Basic " + Base64.getEncoder()
            .encodeToString( ( email + ":" + apiToken ).getBytes( StandardCharsets.UTF_8 ) );
        this.client = HttpClient.newBuilder().connectTimeout( TIMEOUT ).build();
    }

    @Override
    public PageListing listPages( final int maxPages ) throws IOException {
        final String spaceId = spaceId();
        final List< ConfluencePage > out = new ArrayList<>();
        int skipped = 0;
        boolean cut = false;
        String next = "/wiki/api/v2/spaces/" + spaceId + "/pages?body-format=storage&limit=50";
        while ( next != null && out.size() < maxPages ) {
            final PageBatch batch = fetchPageBatch( baseUrl + next, maxPages, out.size() );
            out.addAll( batch.pages() );
            skipped += batch.skipped();
            cut |= batch.cut();
            next = batch.nextUrl();
        }
        // truncated: this response had entries left over, or the cap was reached with a further page to read
        return new PageListing( out, skipped, cut || next != null );
    }

    /** Fetches and parses one results page starting at {@code url}, stopping early once {@code
     *  alreadyCollected} plus what this page has gathered so far reaches {@code maxPages}. */
    private PageBatch fetchPageBatch( final String url, final int maxPages, final int alreadyCollected ) throws IOException {
        final JsonObject o = getJson( url );
        final List< ConfluencePage > pages = new ArrayList<>();
        int skipped = 0;
        boolean cut = false;
        for ( final JsonElement e : o.getAsJsonArray( "results" ) ) {
            if ( alreadyCollected + pages.size() >= maxPages ) {
                cut = true;
                break;
            }
            final Optional< ConfluencePage > parsed = parsePage( e.getAsJsonObject() );
            if ( parsed.isPresent() ) {
                pages.add( parsed.get() );
            } else {
                skipped++;
            }
        }
        final JsonObject links = o.getAsJsonObject( "_links" );
        final String nextUrl = links != null && links.has( "next" ) ? links.get( "next" ).getAsString() : null;
        return new PageBatch( pages, skipped, nextUrl, cut );
    }

    /** @return the parsed page, or empty if it is missing the id/title/storage-body/version/webui-link
     *  fields a listing entry needs (logged and skipped, not a fatal error for the whole listing). */
    private Optional< ConfluencePage > parsePage( final JsonObject page ) {
        final String id = page.has( "id" ) ? page.get( "id" ).getAsString() : null;
        final String title = page.has( "title" ) ? page.get( "title" ).getAsString() : null;
        if ( id == null || title == null ) {
            LOG.warn( "confluence page {} ('{}') has no storage body/version in listing — skipping",
                id == null ? "?" : id, title == null ? "?" : title );
            return Optional.empty();
        }
        final JsonObject body = page.getAsJsonObject( "body" );
        final JsonObject storage = body != null ? body.getAsJsonObject( "storage" ) : null;
        final JsonObject version = page.getAsJsonObject( "version" );
        final JsonObject links = page.getAsJsonObject( "_links" );
        if ( storage == null || !storage.has( "value" ) || version == null || !version.has( "number" )
            || links == null || !links.has( "webui" ) ) {
            LOG.warn( "confluence page {} ('{}') has no storage body/version in listing — skipping", id, title );
            return Optional.empty();
        }
        return Optional.of( new ConfluencePage(
            id,
            title,
            version.get( "number" ).getAsInt(),
            links.get( "webui" ).getAsString(),
            storage.get( "value" ).getAsString() ) );
    }

    private record PageBatch( List< ConfluencePage > pages, int skipped, String nextUrl, boolean cut ) {}

    private String spaceId() throws IOException {
        final JsonObject o = getJson( baseUrl + "/wiki/api/v2/spaces?keys="
            + java.net.URLEncoder.encode( spaceKey, StandardCharsets.UTF_8 ) );
        final var results = o.getAsJsonArray( "results" );
        if ( results == null || results.isEmpty() ) {
            throw new IOException( "Confluence space not found: " + spaceKey );
        }
        return results.get( 0 ).getAsJsonObject().get( "id" ).getAsString();
    }

    private JsonObject getJson( final String url ) throws IOException {
        final URI target = URI.create( url );
        if ( !com.wikantik.util.CredentialAddress.isAllowed( target ) ) {   // a configuration from before SA-131
            throw new IOException( com.wikantik.util.CredentialAddress.refusal( "base_url" ) );
        }
        try {
            com.wikantik.connectors.http.EgressGuard.check( target );   // SSRF: base_url is admin-supplied
        } catch ( final com.wikantik.connectors.http.EgressGuard.EgressBlockedException e ) {
            throw new IOException( "Confluence target blocked by egress policy: " + e.getMessage() );
        }
        final HttpRequest req = HttpRequest.newBuilder( target )
            .header( "Authorization", authHeader )
            .header( "Accept", "application/json" )
            .timeout( TIMEOUT )
            .GET().build();
        final HttpResponse< byte[] > r;
        try {
            r = client.send( req, info -> new CappedBodySubscriber( MAX_BODY_BYTES ) );
        } catch ( final InterruptedException e ) {
            Thread.currentThread().interrupt();
            throw new IOException( "Confluence API request interrupted" );   // fixed string, no token
        }
        if ( r.statusCode() / 100 != 2 ) {
            throw new IOException( "Confluence API returned status " + r.statusCode() + " for " + url );
        }
        return JsonParser.parseString( new String( r.body(), StandardCharsets.UTF_8 ) ).getAsJsonObject();
    }
}
