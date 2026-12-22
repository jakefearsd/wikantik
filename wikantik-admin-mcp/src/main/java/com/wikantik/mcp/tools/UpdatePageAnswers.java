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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Answer fragments and argument hygiene for {@link UpdatePageTool}, kept out of the tool class. */
final class UpdatePageAnswers {

    /** Above this many characters a hash-mismatch answer omits {@code latestContent} (read_page windows instead). */
    static final int MAX_LATEST_CONTENT_CHARS = 20_000;

    /** Prefix some clients put before a content hash; {@code read_page} returns the bare hex. */
    private static final String HASH_PREFIX = "sha256:";

    static final String SYSTEM_PAGE_HINT = "System pages ship with the wiki, so MCP does not edit them by default. "
        + "An operator can list the page in wikantik.systemPages.mcpEditable to make it editable here.";

    private UpdatePageAnswers() {
    }

    /** The hash without surrounding space or a {@code sha256:} prefix; null stays null. */
    static String bareHash( final String raw ) {
        if ( raw == null ) {
            return null;
        }
        final String h = raw.strip();
        return h.regionMatches( true, 0, HASH_PREFIX, 0, HASH_PREFIX.length() ) ? h.substring( HASH_PREFIX.length() ).strip() : h;
    }

    /** Null when every argument is declared in the schema, else a refusal naming the strays and the valid names. */
    static String unknownArguments( final Map< String, Object > arguments, final Map< String, Object > inputSchema ) {
        final Set< String > valid = new LinkedHashSet<>();
        if ( inputSchema.get( "properties" ) instanceof Map< ?, ? > props ) {
            props.keySet().forEach( k -> valid.add( String.valueOf( k ) ) );
        }
        final List< String > strays = new ArrayList<>();
        for ( final String key : arguments.keySet() ) {
            if ( !key.startsWith( "_" ) && !valid.contains( key ) ) {
                strays.add( key );
            }
        }
        return strays.isEmpty() ? null
            : "unknown argument(s): " + String.join( ", ", strays ) + ". Valid arguments: " + String.join( ", ", valid );
    }

    /** Puts {@code latestContent} on a hash-mismatch answer, or says it was omitted and how to refetch. */
    static void addLatestContent( final Map< String, Object > mismatch, final String latest ) {
        if ( latest.length() <= MAX_LATEST_CONTENT_CHARS ) {
            mismatch.put( "latestContent", latest );
            return;
        }
        mismatch.put( "latestContentOmitted", true );
        mismatch.put( "totalChars", latest.length() );
        mismatch.put( "hint", "The page is too large to return here. Call read_page with outline:true, "
            + "then section=<heading> (or offset/limit) to refetch just the part you edit, and "
            + "retry with currentHash, or use edits, which need no hash." );
    }

    static Map< String, Object > editNotApplied( final String pageName, final BodyEdits.Result failed ) {
        final Map< String, Object > answer = new LinkedHashMap<>();
        answer.put( "pageName", pageName );
        answer.put( "updated", false );
        answer.put( "error", "edit not applied" );
        answer.put( "index", failed.index() );
        answer.put( "matches", failed.matches() );
        answer.put( "reason", failed.reason() );
        return answer;
    }

    static io.modelcontextprotocol.spec.McpSchema.CallToolResult notFound( final String pageName ) {
        final Map< String, Object > answer = new LinkedHashMap<>();
        answer.put( "pageName", pageName );
        answer.put( "updated", false );
        answer.put( "error", "not found" );
        return McpToolUtils.jsonResult( McpToolUtils.SHARED_GSON, answer );
    }

    static io.modelcontextprotocol.spec.McpSchema.CallToolResult unchanged( final String pageName, final String contentHash ) {
        final Map< String, Object > answer = new LinkedHashMap<>();
        answer.put( "pageName", pageName );
        answer.put( "updated", false );
        answer.put( "unchanged", true );
        answer.put( "contentHash", contentHash );
        return McpToolUtils.jsonResult( McpToolUtils.SHARED_GSON, answer );
    }

    static io.modelcontextprotocol.spec.McpSchema.CallToolResult mismatch( final String pageName, final String currentText,
                                                                         final String currentHash, final Integer version ) {
        final Map< String, Object > answer = new LinkedHashMap<>();
        answer.put( "pageName", pageName );
        answer.put( "updated", false );
        answer.put( "error", "hash mismatch" );
        answer.put( "currentHash", currentHash );
        addLatestContent( answer, currentText == null ? "" : currentText );
        if ( version != null ) {
            answer.put( "currentVersion", version );
        }
        return McpToolUtils.jsonResult( McpToolUtils.SHARED_GSON, answer );
    }
}
