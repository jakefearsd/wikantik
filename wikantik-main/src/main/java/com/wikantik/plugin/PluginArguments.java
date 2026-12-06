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
package com.wikantik.plugin;

import com.wikantik.util.FileUtil;

import java.io.IOException;
import java.io.StreamTokenizer;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.HashMap;
import java.util.Map;

/**
 * The grammar of the text after a plugin name in {@code [{Plugin a='b' c=d}]}: alternate words are parameter and
 * value, single quotes group, and an empty line starts the body (stored under {@link PluginManager#PARAM_BODY}).
 * The raw text is always kept under {@link PluginManager#PARAM_CMDLINE}. Stateless; the grammar is page-content
 * facing, so it must parse identically across refactors.
 */
final class PluginArguments {

    private PluginArguments() {
    }

    /**
     * @param argstring the text after the plugin name; {@code null} yields an empty map
     * @return the parsed parameters
     * @throws IOException if the argument text cannot be read
     */
    static Map< String, String > parse( final String argstring ) throws IOException {
        final Map< String, String > arglist = new HashMap<>();
        //  Protection against funny users.
        if( argstring == null ) {
            return arglist;
        }

        arglist.put( PluginManager.PARAM_CMDLINE, argstring );
        try( final StringReader in = new StringReader( argstring ) ) {
            final boolean bodyFollows = readParameters( in, arglist );

            //  Now, we'll check the body.
            if( bodyFollows ) {
                final StringWriter out = new StringWriter();
                FileUtil.copyContents( in, out );
                final String bodyContent = out.toString();
                if( bodyContent != null ) {
                    arglist.put( PluginManager.PARAM_BODY, bodyContent );
                }
            }
        }

        return arglist;
    }

    /**
     * Reads parameter/value pairs into {@code arglist} until end of input or an empty line.
     *
     * @return {@code true} when the reader stopped at an empty line, i.e. a body follows
     */
    private static boolean readParameters( final StringReader in, final Map< String, String > arglist ) throws IOException {
        final StreamTokenizer tok = new StreamTokenizer( in );
        tok.eolIsSignificant( true );

        String param = null;
        boolean potentialEmptyLine = false;
        boolean quit = false;
        while( !quit ) {
            final String s;
            final int type = tok.nextToken();

            switch( type ) {
            case StreamTokenizer.TT_EOF:
                quit = true;
                s = null;
                break;

            case StreamTokenizer.TT_WORD:
                s = tok.sval;
                potentialEmptyLine = false;
                break;

            case StreamTokenizer.TT_EOL:
                quit = potentialEmptyLine;
                potentialEmptyLine = true;
                s = null;
                break;

            case StreamTokenizer.TT_NUMBER:
                s = Integer.toString( ( int )tok.nval );
                potentialEmptyLine = false;
                break;

            case '\'':
                s = tok.sval;
                break;

            default:
                s = null;
            }

            //  Assume that alternate words on the line are parameter and value, respectively.
            if( s != null ) {
                if( param == null ) {
                    param = s;
                } else {
                    arglist.put( param, s );
                    param = null;
                }
            }
        }
        return potentialEmptyLine;
    }
}
