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
package com.wikantik.knowledge.mcp;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import com.google.gson.Gson;
import com.wikantik.mcp.AbstractMcpTool;
import com.wikantik.mcp.tools.McpToolUtils;
import com.wikantik.ontology.OntologyModelManager;
import io.modelcontextprotocol.spec.McpSchema;
import org.apache.jena.query.Query;
import org.apache.jena.query.QueryExecution;
import org.apache.jena.query.QueryFactory;
import org.apache.jena.query.QueryParseException;
import org.apache.jena.query.QuerySolution;
import org.apache.jena.query.ResultSet;
import org.apache.jena.query.ResultSetFormatter;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.RDFNode;
import org.apache.jena.riot.Lang;
import org.apache.jena.riot.RDFDataMgr;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Read-only SPARQL over the materialized public ontology (same Jena model the public
 * {@code /sparql} endpoint serves, with RDFS subClassOf entailment). SELECT/ASK return
 * SPARQL-results-JSON; CONSTRUCT/DESCRIBE return Turtle. SPARQL UPDATE is rejected.
 */
public class SparqlQueryTool extends AbstractMcpTool {

    private static final Logger LOG = LogManager.getLogger( SparqlQueryTool.class );
    public static final String TOOL_NAME = "sparql_query";
    private static final long RESULT_CAP = 10_000;
    private static final long TIMEOUT_MS = 30_000;

    private final OntologyModelManager manager;

    public SparqlQueryTool( final OntologyModelManager manager ) {
        this.manager = manager;
    }

    @Override
    public String name() {
        return TOOL_NAME;
    }

    @Override
    public McpSchema.Tool definition() {
        final Map< String, Object > props = new LinkedHashMap<>();
        props.put( "query", Map.of( "type", "string",
                "description", "A read-only SPARQL SELECT, ASK, CONSTRUCT or DESCRIBE query "
                        + "over the Wikantik ontology (wk: namespace). UPDATE is rejected." ) );
        props.put( "format", Map.of( "type", "string",
                "enum", List.of( "standard", "compact" ),
                "description", "SELECT result shape: 'standard' (default) = W3C SPARQL-results-JSON; "
                        + "'compact' = token-dense flat array [{var: value, …}]." ) );
        final McpSchema.JsonSchema input = new McpSchema.JsonSchema( "object",
                props, List.of( "query" ), null, null, null );
        return McpSchema.Tool.builder()
                .name( TOOL_NAME )
                .description( "Runs a read-only SPARQL query over the materialized ontology (page classes, "
                        + "page and tag/cluster-concept metadata, with subClassOf entailment). Use get_ontology "
                        + "first to learn the schema. SELECT/ASK -> SPARQL-results-JSON; CONSTRUCT -> Turtle. "
                        + "Use this for EXACT counts and enumerations (e.g. how many pages of a type, list the pages in a cluster)"
                        + " rather than free-text retrieval." )
                .inputSchema( input )
                .annotations( READ_ONLY_ANNOTATIONS )
                .build();
    }

    @Override
    protected Gson gson() {
        return KnowledgeMcpUtils.GSON;
    }

    @Override
    protected McpSchema.CallToolResult doExecute( final Map< String, Object > arguments ) throws Exception {
        final String queryString = McpToolUtils.getString( arguments, "query" );
        if ( queryString == null || queryString.isBlank() ) {
            return McpToolUtils.errorResult( KnowledgeMcpUtils.GSON, "missing 'query'" );
        }
        final Query query;
        try {
            query = QueryFactory.create( queryString );   // rejects SPARQL UPDATE syntactically
        } catch ( final QueryParseException e ) {
            // Client-supplied query; the caller gets an error result.
            LOG.debug( "sparql_query rejected an unparseable query: {}", e.getMessage() );
            return McpToolUtils.errorResult( KnowledgeMcpUtils.GSON,
                    "invalid SPARQL query (note: UPDATE is not allowed): " + e.getMessage() );
        }
        // A token grants READ-ONLY retrieval, not network access. Reject SERVICE
        // (SSRF) and java: function IRIs (classloading), same as the public /sparql.
        try {
            com.wikantik.ontology.SparqlQueryGuard.rejectUnsafeConstructs( query );
        } catch ( final IllegalArgumentException e ) {
            // Client-supplied query; the caller gets an error result.
            LOG.debug( "sparql_query rejected an unsafe construct: {}", e.getMessage() );
            return McpToolUtils.errorResult( KnowledgeMcpUtils.GSON, e.getMessage() );
        }
        if ( !query.hasLimit() || query.getLimit() > RESULT_CAP ) {
            query.setLimit( RESULT_CAP );
        }
        // Optional token-dense projection for SELECT: a flat [{var:value}] array instead of the
        // verbose W3C SPARQL-results-JSON envelope. Default ("standard") keeps the W3C format.
        final boolean compact = "compact".equalsIgnoreCase( McpToolUtils.getString( arguments, "format" ) );
        final Model data = manager.inferenceSnapshot();
        try ( QueryExecution qe = QueryExecution.create().query( query ).model( data )
                .context( com.wikantik.ontology.SparqlQueryGuard.safeContext() )
                .timeout( TIMEOUT_MS, TimeUnit.MILLISECONDS ).build() ) {
            return formatResult( qe, query, compact );
        } catch ( final RuntimeException e ) {
            LOG.warn( "sparql_query execution failed: {}", e.getMessage() );
            LOG.debug( "sparql_query execution failure detail", e );
            return McpToolUtils.errorResult( KnowledgeMcpUtils.GSON, failureMessage( e ) );
        }
    }

    /** The caller-facing reason for a failed execution; a cancel (the timeout) carries no message of its own. */
    static String failureMessage( final RuntimeException e ) {
        if ( e instanceof org.apache.jena.query.QueryCancelledException ) {
            return "query exceeded the " + TIMEOUT_MS / 1000 + " s time limit and was cancelled";
        }
        // The detail may carry internal paths/state: it is logged by the caller, never returned (same text as /sparql).
        return "query execution failed";
    }

    /** Renders a query execution's results by query form (SELECT/ASK/CONSTRUCT/DESCRIBE). */
    private McpSchema.CallToolResult formatResult( final QueryExecution qe, final Query query, final boolean compact ) {
        if ( compact && query.isSelectType() ) {
            // Text only: structuredContent must be an object, and a client that validates refuses this array.
            return McpToolUtils.jsonTextResult( KnowledgeMcpUtils.GSON, compactRows( qe.execSelect() ) );
        }
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        if ( query.isSelectType() ) {
            ResultSetFormatter.outputAsJSON( out, qe.execSelect() );
        } else if ( query.isAskType() ) {
            ResultSetFormatter.outputAsJSON( out, qe.execAsk() );
        } else if ( query.isConstructType() || query.isDescribeType() ) {
            final Model m = query.isConstructType() ? qe.execConstruct() : qe.execDescribe();
            RDFDataMgr.write( out, m, Lang.TURTLE );
        } else {
            return McpToolUtils.errorResult( KnowledgeMcpUtils.GSON, "unsupported query form" );
        }
        return McpSchema.CallToolResult.builder()
                .content( List.of( new McpSchema.TextContent( out.toString( StandardCharsets.UTF_8 ) ) ) )
                .build();
    }

    /** Flatten a SELECT result set to {@code [{var: value, …}]} — literals as lexical form, URIs as string. */
    private static List< Map< String, String > > compactRows( final ResultSet rs ) {
        final List< String > vars = rs.getResultVars();
        final List< Map< String, String > > rows = new ArrayList<>();
        while ( rs.hasNext() ) {
            final QuerySolution sol = rs.next();
            final Map< String, String > row = new LinkedHashMap<>();
            for ( final String v : vars ) {
                final RDFNode n = sol.get( v );
                if ( n != null ) {
                    row.put( v, n.isLiteral() ? n.asLiteral().getLexicalForm() : n.toString() );
                }
            }
            rows.add( row );
        }
        return rows;
    }
}
