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

import com.wikantik.api.exceptions.PluginException;
import org.apache.commons.lang3.StringUtils;

import java.util.Arrays;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * The glob grammar of the referral plugins' {@code include} and {@code exclude} parameters, split out of
 * {@link AbstractReferralPlugin} so that the base class keeps only the plugin lifecycle. Stateless: the compiled
 * pattern arrays stay in the plugin's protected fields.
 */
final class ReferralPatterns {

    /** Regex metacharacters (other than the glob wildcards) that must be backslash-escaped to match literally. */
    private static final String REGEX_LITERALS = ".\\()[]{}^$+|";

    private ReferralPatterns() {
    }

    /**
     * Converts a glob pattern to a regex pattern. Only {@code *} (any run) and {@code ?} (any one character)
     * are wildcards; every other regex metacharacter is escaped so it matches literally.
     *
     * @param glob The glob pattern
     * @return The equivalent regex pattern
     */
    static String globToRegex( final String glob ) {
        final StringBuilder regex = new StringBuilder();
        for( int i = 0; i < glob.length(); i++ ) {
            final char c = glob.charAt( i );
            if( c == '*' ) {
                regex.append( ".*" );
            } else if( c == '?' ) {
                regex.append( '.' );
            } else {
                if( REGEX_LITERALS.indexOf( c ) >= 0 ) {
                    regex.append( '\\' );
                }
                regex.append( c );
            }
        }
        return regex.toString();
    }

    /**
     * Compiles a comma-separated list of glob patterns into an array of {@link Pattern}s.
     *
     * @param csv       the comma-separated glob patterns, or {@code null}
     * @param paramName the parameter name (for error messages)
     * @return compiled patterns; empty array if {@code csv} is {@code null}
     * @throws PluginException if any pattern has invalid syntax
     */
    static Pattern[] compile( final String csv, final String paramName ) throws PluginException {
        if ( csv == null ) {
            return new Pattern[0];
        }
        try {
            final String[] ptrns = StringUtils.split( csv, "," );
            final Pattern[] compiled = new Pattern[ ptrns.length ];
            for ( int i = 0; i < ptrns.length; i++ ) {
                compiled[ i ] = Pattern.compile( globToRegex( ptrns[ i ] ) );
            }
            return compiled;
        } catch ( final PatternSyntaxException e ) {
            throw new PluginException( paramName + "-parameter has a malformed pattern: " + e.getMessage(), e );
        }
    }

    /**
     * If include patterns exist, then by default only pages matching one of them are included, minus any that match
     * an exclude pattern. {@code include='*'} means the same as no include.
     *
     * @param include  compiled include patterns (empty means everything)
     * @param exclude  compiled exclude patterns
     * @param pageName the page to test
     * @return whether the page passes both lists
     */
    static boolean shouldInclude( final Pattern[] include, final Pattern[] exclude, final String pageName ) {
        boolean includeThis = include.length == 0
                || Arrays.stream( include ).anyMatch( pattern -> pattern.matcher( pageName ).matches() );

        if( exclude.length > 0
                && Arrays.stream( exclude ).anyMatch( pattern -> pattern.matcher( pageName ).matches() ) ) {
            includeThis = false;
        }
        return includeThis;
    }
}
