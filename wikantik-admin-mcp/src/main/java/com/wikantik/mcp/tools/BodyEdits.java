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
import java.util.List;
import java.util.Map;

/**
 * Anchored body edits for {@code update_page}: {@code {old,new,replaceAll?}}, {@code {append}} and
 * {@code {insertAfterHeading,text}}, applied in order to a page body (frontmatter already stripped).
 *
 * <p>Matching treats CRLF and LF as equal: the body and every edit string are normalised to LF, the
 * edits run, and the result goes back to CRLF when the original body used CRLF. All-or-nothing: the
 * first edit that cannot be applied yields a {@link Result} naming its index and match count.</p>
 */
final class BodyEdits {

    /** Outcome of {@link #apply}: the new body, or the failing edit's index, match count and reason. */
    record Result( String body, int index, int matches, String reason ) {
        boolean ok() {
            return body != null;
        }

        static Result success( final String body ) {
            return new Result( body, -1, -1, null );
        }

        static Result failure( final int index, final int matches, final String reason ) {
            return new Result( null, index, matches, reason );
        }
    }

    private BodyEdits() {
    }

    /**
     * @param pageUsesCrlf true when most of the stored page's line breaks (frontmatter included) are CRLF; the
     *                     whole edited body then goes back to CRLF, otherwise to LF
     */
    static Result apply( final String originalBody, final List< ? > edits, final boolean pageUsesCrlf ) {
        String body = toLf( originalBody == null ? "" : originalBody );
        for ( int i = 0; i < edits.size(); i++ ) {
            if ( !( edits.get( i ) instanceof Map< ?, ? > edit ) ) {
                return Result.failure( i, 0, "each edit must be an object" );
            }
            final String kind = EditShape.kindOf( edit );
            final String shape = EditShape.problem( edit, kind );
            if ( shape != null ) {
                return Result.failure( i, 0, shape );
            }
            final Result step = switch ( kind ) {
                case "old" -> replace( body, edit, i );
                case "append" -> append( body, edit, i );
                default -> insertAfterHeading( body, edit, i );
            };
            if ( !step.ok() ) {
                return step;
            }
            if ( EditText.looksLikeFrontmatter( step.body() ) && !EditText.looksLikeFrontmatter( body ) ) {
                return Result.failure( i, 0, "this edit would make the body start with a --- block that reads as "
                    + "frontmatter; change metadata through the metadata argument instead" );
            }
            body = step.body();
        }
        return Result.success( pageUsesCrlf ? body.replace( "\n", "\r\n" ) : body );
    }

    private static String toLf( final String s ) {
        return s.replace( "\r\n", "\n" );
    }

    private static Result replace( final String body, final Map< ?, ? > edit, final int index ) {
        if ( !( edit.get( "old" ) instanceof String oldRaw ) || oldRaw.isEmpty() ) {
            return Result.failure( index, 0, "old must be a non-empty string" );
        }
        if ( !( edit.get( "new" ) instanceof String newRaw ) ) {
            return Result.failure( index, 0, "new must be a string (use \"\" to delete the old text)" );
        }
        final String old = toLf( oldRaw );
        final String replacement = toLf( newRaw );
        int count = 0;
        for ( int at = body.indexOf( old ); at >= 0; at = body.indexOf( old, at + 1 ) ) {
            count++;
        }
        final boolean all = Boolean.TRUE.equals( edit.get( "replaceAll" ) );
        if ( count == 0 ) {
            return Result.failure( index, 0, "old text not found in the page body" );
        }
        if ( count > 1 && !all ) {
            return Result.failure( index, count, "old text matches " + count + " places; add surrounding text "
                + "to make it unique, or set replaceAll" );
        }
        return Result.success( all ? body.replace( old, replacement )
            : body.substring( 0, body.indexOf( old ) ) + replacement + body.substring( body.indexOf( old ) + old.length() ) );
    }

    private static Result append( final String body, final Map< ?, ? > edit, final int index ) {
        if ( !( edit.get( "append" ) instanceof String raw ) || raw.isBlank() ) {
            return Result.failure( index, 0, "append must be a non-blank string" );
        }
        final String text = EditText.trimBlankEdges( toLf( raw ) );
        final String head = EditText.stripTrailingNewlines( body );
        if ( head.isEmpty() ) {
            return Result.success( text + "\n" );
        }
        return Result.success( head + EditText.separator( head, text ) + text + "\n" );
    }

    private static Result insertAfterHeading( final String body, final Map< ?, ? > edit, final int index ) {
        if ( !( edit.get( "insertAfterHeading" ) instanceof String h ) || h.isBlank() ) {
            return Result.failure( index, 0, "insertAfterHeading must be the heading text" );
        }
        if ( !( edit.get( "text" ) instanceof String raw ) || raw.isBlank() ) {
            return Result.failure( index, 0, "text must be a non-blank string with insertAfterHeading" );
        }
        final String wanted = h.replaceFirst( "^\\s*#+", "" ).strip();
        final List< MarkdownHeadings.Heading > headings = MarkdownHeadings.scan( body );
        final List< MarkdownHeadings.Heading > hits = new ArrayList<>();
        for ( final MarkdownHeadings.Heading hd : headings ) {
            if ( hd.text( body ).equals( wanted ) ) {
                hits.add( hd );
            }
        }
        if ( hits.size() != 1 ) {
            return Result.failure( index, hits.size(), hits.isEmpty()
                ? "no heading with that text (headings inside code fences do not count)"
                : "the heading text matches " + hits.size() + " headings; it must be unique" );
        }
        final int pos = MarkdownHeadings.sectionInsertPoint( body, headings, hits.get( 0 ) );
        final String before = body.substring( 0, pos );
        final String text = EditText.trimBlankEdges( toLf( raw ) );
        final String after = body.substring( pos );
        return Result.success( before + EditText.separator( before, text ) + text + ( after.isEmpty() ? "\n" : after ) );
    }

}
