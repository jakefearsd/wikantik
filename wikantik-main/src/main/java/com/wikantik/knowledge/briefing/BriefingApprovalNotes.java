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
package com.wikantik.knowledge.briefing;

import com.wikantik.attestation.ApprovalState;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** The `approval` object of a page (DPA-21), as the markdown briefing words it. */
final class BriefingApprovalNotes {

    private BriefingApprovalNotes() {
    }

    /** The line that goes before a page's text, and a blank line; empty for a page without an approval. */
    static String before( final Map< String, Object > approval ) {
        if ( approval == null ) {
            return "";
        }
        final StringBuilder line = new StringBuilder( "> Design approval: " ).append( words( approval ) );
        if ( approval.get( "changed" ) instanceof List< ? > ids && !ids.isEmpty() ) {
            line.append( "; changed: " ).append( String.join( ", ", ids.stream().map( String::valueOf ).toList() ) );
        }
        final Object state = approval.get( "state" );
        if ( ApprovalState.CHANGED_SINCE_APPROVAL.wire().equals( state )
                || ApprovalState.CHANGED_SINCE_BUILT.wire().equals( state ) ) {
            line.append( ". The text below is not the approved one." );
        }
        return line.append( "\n\n" ).toString();
    }

    /** The end of a pointer line; empty for a page without an approval. */
    static String after( final Map< String, Object > approval ) {
        return approval == null ? "" : " [design approval: " + words( approval ) + ']';
    }

    /** The state, then in brackets the other members the caller was given, each on the one line. */
    private static String words( final Map< String, Object > approval ) {
        final List< String > members = new ArrayList<>();
        for ( final String name : List.of( "version", "at", "by", "item", "url" ) ) {
            final Object value = approval.get( name );
            if ( value != null ) {
                members.add( name + ' ' + String.valueOf( value ).replaceAll( "\\s+", " " ) );
            }
        }
        final String state = String.valueOf( approval.get( "state" ) );
        return members.isEmpty() ? state : state + " (" + String.join( ", ", members ) + ')';
    }
}
