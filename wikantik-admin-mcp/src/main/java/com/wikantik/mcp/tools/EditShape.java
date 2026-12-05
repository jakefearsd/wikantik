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

import java.util.Map;
import java.util.Set;

/** Which kind an {@code edits} item is, and whether it holds only that kind's keys. */
final class EditShape {

    private static final Map< String, Set< String > > KINDS = Map.of(
        "old", Set.of( "old", "new", "replaceAll" ),
        "append", Set.of( "append" ),
        "insertAfterHeading", Set.of( "insertAfterHeading", "text" ) );

    /** The edit's kind key ("old", "append", "insertAfterHeading"), "" for none, "*" for more than one. */
    static String kindOf( final Map< ?, ? > edit ) {
        String found = "";
        for ( final String k : KINDS.keySet() ) {
            if ( edit.get( k ) != null ) {
                found = found.isEmpty() ? k : "*";
            }
        }
        return found;
    }

    /** Null when the edit holds one kind and only that kind's keys, else why not. */
    static String problem( final Map< ?, ? > edit, final String kind ) {
        if ( kind.isEmpty() ) {
            return "an edit needs one of: old+new, append, insertAfterHeading+text";
        }
        if ( "*".equals( kind ) ) {
            return "an edit holds more than one kind (old/new, append, insertAfterHeading); send one edit per kind";
        }
        final Set< String > allowed = KINDS.get( kind );
        for ( final Object key : edit.keySet() ) {
            if ( !allowed.contains( String.valueOf( key ) ) ) {
                return "unknown key '" + key + "' in a " + kind + " edit; valid keys: " + String.join( ", ", allowed );
            }
        }
        return null;
    }

}
