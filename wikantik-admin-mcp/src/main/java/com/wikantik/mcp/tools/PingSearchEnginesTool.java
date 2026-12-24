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
package com.wikantik.mcp.tools;

import com.wikantik.mcp.AbstractMcpTool;

import io.modelcontextprotocol.spec.McpSchema;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

/**
 * MCP tool that notifies search engines about content changes. Supports
 * Google Sitemap Ping and IndexNow. Agents decide when to notify, typically
 * after a cluster publish.
 */
public class PingSearchEnginesTool extends AbstractMcpTool {

    private static final Logger LOG = LogManager.getLogger( PingSearchEnginesTool.class );
    public static final String TOOL_NAME = "ping_search_engines";

    private static final Duration TIMEOUT = Duration.ofSeconds( 10 );

    private final String baseUrl;
    private final String indexNowApiKey;
    private final HttpClient httpClient;

    public PingSearchEnginesTool( final String baseUrl, final String indexNowApiKey,
                                   final HttpClient httpClient ) {
        this.baseUrl = baseUrl != null && baseUrl.endsWith( "/" )
                ? baseUrl.substring( 0, baseUrl.length() - 1 ) : baseUrl;
        this.indexNowApiKey = indexNowApiKey;
        this.httpClient = httpClient;
    }

    /** The configured base URL (trailing slash stripped). Exposed for wiring tests. */
    public String baseUrl() {
        return baseUrl;
    }

    @Override
    public String name() {
        return TOOL_NAME;
    }

    @Override
    public McpSchema.Tool definition() {
        final Map< String, Object > properties = new LinkedHashMap<>();
        properties.put( "service", Map.of(
                "type", "string",
                "enum", List.of( "indexnow", "google_ping", "all" ),
                "description", "Which search engine notification service to use",
                "examples", List.of( "indexnow" )
        ) );
        properties.put( "urls", Map.of(
                "type", "array",
                "items", Map.of( "type", "string" ),
                "description", "Specific page URLs to submit (IndexNow). If omitted, submits sitemap URL.",
                "examples", List.of( List.of(
                        "https://wiki.example.com/HybridRetrieval",
                        "https://wiki.example.com/AgentMemory"
                ) )
        ) );

        final Map< String, Object > outputSchema = new LinkedHashMap<>();
        outputSchema.put( "type", "object" );
        outputSchema.put( "examples", List.of( Map.of(
                "results", List.of(
                        Map.of(
                                "service", "indexnow",
                                "success", true,
                                "submittedUrls", 2,
                                "httpStatus", 200
                        )
                )
        ) ) );

        return McpSchema.Tool.builder()
                .name( TOOL_NAME )
                .description( "Notify search engines about content changes. Supports Google Sitemap Ping " +
                        "(submits sitemap URL) and IndexNow (submits specific page URLs). " +
                        "Use after publishing a cluster or making significant content updates." )
                .inputSchema( new McpSchema.JsonSchema( "object", properties, List.of( "service" ), null, null, null ) )
                .outputSchema( outputSchema )
                // readOnlyHint=false + openWorldHint=true: pings external search engines (Google/IndexNow)
                // — an external, observable side effect, so harnesses can gate on it. Idempotent (re-ping is safe).
                .annotations( new McpSchema.ToolAnnotations( null, false, false, true, true, null ) )
                .build();
    }

    @SuppressWarnings( "unchecked" )
    @Override
    protected McpSchema.CallToolResult doExecute( final Map< String, Object > arguments ) throws Exception {
        final String service = McpToolUtils.getString( arguments, "service" );
        if ( service == null || service.isBlank() ) {
            return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON, "Missing required parameter: service" );
        }

        final List< String > urls = ( List< String > ) arguments.get( "urls" );
        final List< Map< String, Object > > results = new ArrayList<>();

        if ( "google_ping".equals( service ) || "all".equals( service ) ) {
            results.add( pingGoogle() );
        }
        if ( "indexnow".equals( service ) || "all".equals( service ) ) {
            results.add( pingIndexNow( urls ) );
        }

        final Map< String, Object > result = new LinkedHashMap<>();
        result.put( "results", results );
        return McpToolUtils.jsonResult( McpToolUtils.SHARED_GSON, result );
    }

    private Map< String, Object > pingGoogle() {
        final Map< String, Object > entry = new LinkedHashMap<>();
        entry.put( "service", "google_ping" );

        // D18: an empty/null/relative baseUrl produced "/sitemap.xml" which is not a
        // valid public URL — Google rejected it and the tool reported success=false
        // with a confusing message. Bail with a clear error explaining the config.
        if ( !isAbsoluteBaseUrl( baseUrl ) ) {
            entry.put( "success", false );
            entry.put( "error", "ping_search_engines requires an absolute wikantik.baseURL "
                    + "(scheme + host); current value is '" + baseUrl + "'. "
                    + "Set wikantik.baseURL=https://your.wiki.example.com in wikantik-custom.properties." );
            return entry;
        }

        try {
            final String sitemapUrl = baseUrl + "/sitemap.xml";
            final String pingUrl = "https://www.google.com/ping?sitemap="
                    + URLEncoder.encode( sitemapUrl, StandardCharsets.UTF_8 );

            final HttpRequest request = HttpRequest.newBuilder()
                    .uri( URI.create( pingUrl ) )
                    .timeout( TIMEOUT )
                    .GET()
                    .build();

            final HttpResponse< String > response = httpClient.send( request,
                    HttpResponse.BodyHandlers.ofString() );

            entry.put( "success", response.statusCode() >= 200 && response.statusCode() < 300 );
            entry.put( "status", response.statusCode() );
            entry.put( "sitemapUrl", sitemapUrl );
        } catch ( final Exception e ) {
            LOG.info( "Google sitemap ping failed for baseUrl={}: {}", baseUrl, e.getMessage() );
            entry.put( "success", false );
            entry.put( "error", "Google ping failed: " + e.getMessage() );
        }

        return entry;
    }

    private Map< String, Object > pingIndexNow( final List< String > urls ) {
        final Map< String, Object > entry = new LinkedHashMap<>();
        entry.put( "service", "indexnow" );

        // D18: also fail-fast for IndexNow when baseUrl is not absolute; the host
        // extraction otherwise produces "null" and IndexNow rejects the request.
        if ( !isAbsoluteBaseUrl( baseUrl ) ) {
            entry.put( "success", false );
            entry.put( "error", "ping_search_engines requires an absolute wikantik.baseURL "
                    + "(scheme + host); current value is '" + baseUrl + "'." );
            return entry;
        }

        if ( indexNowApiKey == null || indexNowApiKey.isBlank() ) {
            entry.put( "success", false );
            entry.put( "error", "IndexNow apiKey not configured. Set wikantik.indexnow.apiKey " +
                    "in wikantik-custom.properties to enable IndexNow notifications." );
            return entry;
        }

        try {
            final List< String > submitUrls;
            if ( urls != null && !urls.isEmpty() ) {
                // Restrict to the configured baseUrl to prevent SSRF / arbitrary pings.
                // Any URL outside the wiki we're notifying about makes no sense for
                // IndexNow anyway — the spec requires host match.
                for ( final String url : urls ) {
                    if ( !isWithinBase( url ) ) {
                        entry.put( "success", false );
                        entry.put( "error", "Rejected URL outside configured baseUrl: " + url );
                        return entry;
                    }
                }
                submitUrls = urls;
            } else {
                submitUrls = List.of( baseUrl + "/sitemap.xml" );
            }

            // Build JSON body for IndexNow batch API
            final com.google.gson.JsonObject body = new com.google.gson.JsonObject();
            body.addProperty( "host", extractHost( baseUrl ) );
            body.addProperty( "key", indexNowApiKey );
            final com.google.gson.JsonArray urlList = new com.google.gson.JsonArray();
            submitUrls.forEach( urlList::add );
            body.add( "urlList", urlList );

            final HttpRequest request = HttpRequest.newBuilder()
                    .uri( URI.create( "https://api.indexnow.org/indexnow" ) )
                    .timeout( TIMEOUT )
                    .header( "Content-Type", "application/json" )
                    .POST( HttpRequest.BodyPublishers.ofString( BODY_GSON.toJson( body ) ) )
                    .build();

            final HttpResponse< String > response = httpClient.send( request,
                    HttpResponse.BodyHandlers.ofString() );

            entry.put( "success", response.statusCode() >= 200 && response.statusCode() < 300 );
            entry.put( "status", response.statusCode() );
            entry.put( "urlsSubmitted", submitUrls.size() );
        } catch ( final IOException e ) {
            recordFailure( entry, baseUrl, e );
        } catch ( final InterruptedException e ) {
            Thread.currentThread().interrupt();
            recordFailure( entry, baseUrl, e );
        }

        return entry;
    }

    private void recordFailure( final Map< String, Object > entry, final String baseUrl, final Exception e ) {
        LOG.info( "IndexNow ping failed for host={}: {}", extractHost( baseUrl ), e.getMessage() );
        entry.put( "success", false );
        entry.put( "error", "IndexNow ping failed: " + e.getMessage() );
    }

    /** No HTML escaping: URLs carry {@code &} and {@code =}, and the endpoint reads plain JSON. */
    private static final com.google.gson.Gson BODY_GSON = new com.google.gson.GsonBuilder().disableHtmlEscaping().create();

    private boolean isWithinBase( final String url ) {
        if ( baseUrl == null || url == null ) {
            return false;
        }
        try {
            final URI base = URI.create( baseUrl );
            final URI candidate = URI.create( url );
            if ( base.getScheme() == null || candidate.getScheme() == null
                    || !base.getScheme().equalsIgnoreCase( candidate.getScheme() ) ) {
                return false;
            }
            if ( base.getHost() == null || candidate.getHost() == null
                    || !base.getHost().equalsIgnoreCase( candidate.getHost() ) ) {
                return false;
            }
            return base.getPort() == candidate.getPort();
        } catch ( final IllegalArgumentException e ) {
            LOG.info( "Rejecting malformed URL '{}' against baseUrl '{}': {}", url, baseUrl, e.getMessage() );
            return false;
        }
    }

    /**
     * D18: returns true when {@code baseUrl} is an absolute http(s) URL with a host —
     * the precondition for both ping endpoints to work.
     */
    static boolean isAbsoluteBaseUrl( final String baseUrl ) {
        if ( baseUrl == null || baseUrl.isBlank() ) {
            return false;
        }
        try {
            final URI uri = URI.create( baseUrl );
            return uri.isAbsolute()
                    && ( "http".equalsIgnoreCase( uri.getScheme() ) || "https".equalsIgnoreCase( uri.getScheme() ) )
                    && uri.getHost() != null && !uri.getHost().isEmpty();
        } catch ( final IllegalArgumentException e ) {
            // An unparseable base URL is reported to the caller as not configured.
            LOG.debug( "Base URL '{}' is not a valid URI; treating the wiki as not publicly configured: {}", baseUrl, e.getMessage() );
            return false;
        }
    }

    private static String extractHost( final String url ) {
        if ( url == null ) return "localhost";
        try {
            return URI.create( url ).getHost();
        } catch ( final Exception e ) {
            LOG.info( "Could not extract host from URL '{}' — defaulting to localhost: {}", url, e.getMessage() );
            return "localhost";
        }
    }
}
