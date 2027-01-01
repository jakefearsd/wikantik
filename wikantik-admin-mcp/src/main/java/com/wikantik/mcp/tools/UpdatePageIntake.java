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

import com.wikantik.attestation.SaveApproval;
import io.modelcontextprotocol.spec.McpSchema;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Request intake and result helpers for {@link UpdatePageTool}, kept apart so the tool class holds only the
 * read-build-save flow. Every {@code refuse*} method returns {@code null} when the call passes its checks;
 * the order the tool applies them in is part of the tool's contract.
 */
final class UpdatePageIntake {

    private static final Logger LOG = LogManager.getLogger( UpdatePageIntake.class );

    private UpdatePageIntake() {
    }

    /** Refuses unknown argument names, {@code edits} combined with {@code content}, and a malformed edits list. */
    static McpSchema.CallToolResult refuseMalformedArguments( final Map< String, Object > arguments,
                                                                final String pageName,
            final Map< String, Object > inputSchema ) {
        final String unknown = UpdatePageAnswers.unknownArguments( arguments, inputSchema );
        if ( unknown != null ) {
            LOG.warn( "update_page refused: {}", unknown );
            return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON, unknown );
        }
        final boolean hasEdits = arguments.get( "edits" ) != null;
        if ( hasEdits && McpToolUtils.getString( arguments, "content" ) != null ) {
            LOG.warn( "update_page refused for {}: edits together with content", pageName );
            return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON,
                "send either edits or content, not both",
                "edits change the current body in place; content replaces it. Use edits for a small change, "
                    + "content for a full rewrite." );
        }
        if ( hasEdits && ( !( arguments.get( "edits" ) instanceof List< ? > l ) || l.isEmpty() ) ) {
            LOG.warn( "update_page refused for {}: edits is not a non-empty list", pageName );
            return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON,
                "edits must be a non-empty list of {old,new} / {append} / {insertAfterHeading,text} objects" );
        }
        return null;
    }

    /** Collects the non-blank, trimmed keys of the {@code removeKeys} argument (anything non-iterable yields none). */
    static List< String > parseRemoveKeys( final Object rawArgument ) {
        final List< String > removeKeys = new ArrayList<>();
        if ( rawArgument instanceof Iterable< ? > raw ) {
            for ( final Object key : raw ) {
                if ( key != null && !key.toString().isBlank() ) {
                    removeKeys.add( key.toString().trim() );
                }
            }
        }
        return removeKeys;
    }

    /** Refuses removing {@code canonical_id}, and a call that asks for no change at all. */
    static McpSchema.CallToolResult refuseEmptyOrForbiddenChange( final String content, final List< ? > edits,
            final Map< String, Object > metadata, final List< String > removeKeys ) {
        // canonical_id is the page's rename-stable identity. Removing it would make the
        // save-time filter mint a fresh one, orphaning the page's history and every citation
        // pinned to it — so refuse rather than let an agent do that by accident.
        if ( removeKeys.contains( "canonical_id" ) ) {
            return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON,
                "removeKeys cannot remove 'canonical_id'",
                "canonical_id is the page's stable identity across renames; dropping it would "
                    + "orphan the page's history. Remove the other keys and leave it in place." );
        }
        if ( content == null && edits == null && metadata == null && removeKeys.isEmpty() ) {
            return McpToolUtils.errorResult( McpToolUtils.SHARED_GSON,
                "provide edits (anchored changes), content (the new body), metadata (frontmatter fields to merge), "
                    + "and/or removeKeys (frontmatter fields to delete) — nothing to update" );
        }
        return null;
    }

    /** Refuses a metadata field whose value is null (the same text write_pages gives); null when none is. */
    static McpSchema.CallToolResult refuseNullMetadataValue( final String pageName,
                                                                      final Map< String, Object > metadata ) {
        for ( final Map.Entry< String, Object > field : metadata.entrySet() ) {
            if ( field.getValue() == null ) {
                final Map< String, Object > refused = new LinkedHashMap<>();
                refused.put( "pageName", pageName );
                refused.put( "updated", false );
                refused.put( "error", "metadata field '" + field.getKey()
                    + "' must not be null; omit the field instead" );
                return McpToolUtils.jsonResult( McpToolUtils.SHARED_GSON, refused );
            }
        }
        return null;
    }

    /** True when an edits-only call (no metadata work) would save the very body already on the page. */
    static boolean editsLeftBodyUnchanged( final List< ? > edits, final Map< String, Object > metadata,
            final List< String > removeKeys, final String newBody, final String oldBody ) {
        return edits != null && metadata == null && removeKeys.isEmpty()
            && newBody.equals( oldBody );
    }

    /**
     * Existing frontmatter is the base; content-frontmatter + the explicit metadata arg override field-by-field.
     * Removal runs AFTER the merge so one call can set one field and retire another.
     */
    static Map< String, Object > mergeMetadata( final Map< String, Object > existing,
            final Map< String, Object > overrides, final List< String > removeKeys ) {
        final Map< String, Object > merged = new LinkedHashMap<>( existing );
        merged.putAll( overrides );
        for ( final String key : removeKeys ) {
            merged.remove( key );
        }
        return merged;
    }

    /** The {@code updated:true} answer; the version falls back to {@code versionBefore + 1} when the outcome has none. */
    static McpSchema.CallToolResult successAnswer( final String pageName, final String currentText,
            final String savedText, final com.wikantik.api.pages.SaveOutcome outcome, final int versionBefore ) {
        return successAnswer( pageName, currentText, savedText, outcome, versionBefore, false, SaveApproval.NONE );
    }

    /**
     * As above; {@code postSaveFailed} adds the {@code post_save_failed} warning (the page is stored all the same), and
     * {@code approval} the page's {@code approval} object and its warnings.
     */
    static McpSchema.CallToolResult successAnswer( final String pageName, final String currentText,
            final String savedText, final com.wikantik.api.pages.SaveOutcome outcome, final int versionBefore,
            final boolean postSaveFailed, final SaveApproval approval ) {
        final Map< String, Object > ok = new LinkedHashMap<>();
        ok.put( "pageName", pageName );
        ok.put( "updated", true );
        ok.put( "newContentHash", McpToolUtils.computeContentHash( savedText == null ? "" : savedText ) );
        ok.put( "newVersion", McpToolUtils.normalizeVersion( outcome != null && outcome.version() > 0 ? outcome.version() : versionBefore + 1 ) );
        // Reader surfaces show values; an edit that started from one of them drops the tokens: say so.
        final java.util.List< com.wikantik.api.frontmatter.schema.FieldViolation > extra =
            new java.util.ArrayList<>( com.wikantik.livevalues.LiveValueLoss.warnings( currentText, savedText ) );
        extra.addAll( approval.warnings() );
        if ( postSaveFailed ) {
            extra.add( SaveWarnings.postSaveFailed() );
        }
        SaveWarnings.attach( ok, pageName, extra );
        if ( approval.approval() != null ) {
            ok.put( "approval", approval.approval() );
        }
        return McpToolUtils.jsonResult( McpToolUtils.SHARED_GSON, ok );
    }

    /** True when the caller supplied a lock hash and it is not the page's current one; a blank hash means "no lock". */
    static boolean hashMismatch( final String expectedHash, final String currentHash ) {
        return expectedHash != null && !expectedHash.isBlank() && !expectedHash.equals( currentHash );
    }
}
