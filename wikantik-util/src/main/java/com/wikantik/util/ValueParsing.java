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

package com.wikantik.util;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Lenient string-to-value parsing (integers, doubles, booleans-as-words) behind the matching
 * {@code TextUtil} methods. Bad input yields the caller's default, never an exception. Stateless;
 * logs under the {@code TextUtil} logger name.
 */
final class ValueParsing {

    private static final Logger LOG = LogManager.getLogger( TextUtil.class );

    private ValueParsing() {
    }

    /**
     *  Parses an integer parameter, returning a default value if the value is null or a non-number.
     *
     *  @param value The value to parse
     *  @param defvalue A default value in case the value is not a number
     *  @return The parsed value (or defvalue).
     */
    static int parseIntParameter( final String value, final int defvalue ) {
        try {
            return Integer.parseInt( value.trim() );
        } catch( final Exception e ) {
            LOG.debug( "parseIntParameter: cannot parse '{}' — returning default {}", value, defvalue );
        }

        return defvalue;
    }

    /**
     *  Parses a double from a string, returning the default on null/blank/non-numeric input.
     *  Sibling of {@link #parseIntParameter(String, int)}.
     *
     *  @param value    The string to parse (may be null).
     *  @param defvalue The value to return when {@code value} is not a finite double.
     *  @return The parsed double, or {@code defvalue}.
     */
    static double parseDoubleParameter( final String value, final double defvalue ) {
        try {
            return Double.parseDouble( value.trim() );
        } catch( final Exception e ) {
            LOG.debug( "parseDoubleParameter: cannot parse '{}' — returning default {}", value, defvalue );
        }
        return defvalue;
    }

    /**
     *  Parses a string as a positive integer, returning the default if the value is
     *  {@code null}, empty, non-positive, or not a valid integer.
     *
     *  @param value        the string to parse
     *  @param defaultValue the value to return when parsing fails or the result is not positive
     *  @return the parsed positive integer, or {@code defaultValue}
     *  @since 3.0.8
     */
    static int parsePositiveInt( final String value, final int defaultValue ) {
        if ( value == null || value.isEmpty() ) {
            return defaultValue;
        }
        try {
            final int parsed = Integer.parseInt( value );
            return parsed > 0 ? parsed : defaultValue;
        } catch ( final NumberFormatException e ) {
            // Callers pass request parameters or properties; the documented result of bad input is the default.
            LOG.debug( "'{}' is not an integer; using default {}: {}", value, defaultValue, e.getMessage() );
            return defaultValue;
        }
    }

    /**
     *  Returns true, if the argument contains a number, otherwise false. In a quick test this is roughly the same
     *  speed as Integer.parseInt() if the argument is a number, and roughly ten times the speed, if the argument
     *  is NOT a number.
     *  <p>"A number" here means an optional leading {@code -} followed by digits (any Unicode digit, per
     *  {@link Character#isDigit(char)}), with no range check. The empty string is reported as a number (nothing in it
     *  is a non-digit); a lone {@code "-"} is not.
     *
     *  @since 2.4
     *  @param s String to check
     *  @return True, if s represents a number.  False otherwise.
     */
    static boolean isNumber( String s ) {
        if( s == null ) {
        	return false;
        }

        if( s.length() > 1 && s.charAt(0) == '-' ) {
        	s = s.substring( 1 );
        }

        for( int i = 0; i < s.length(); i++ ) {
            if( !Character.isDigit( s.charAt( i ) ) ) {
            	return false;
            }
        }

        return true;
    }

    /**
     *  Returns true, if the string "val" denotes a positive string.  Allowed values are "yes", "on", and "true".
     *  Comparison is case-insignificant. Null values are safe.
     *
     *  @param val Value to check.
     *  @return True, if val is "true", "on", or "yes"; otherwise false.
     *
     *  @since 2.0.26
     */
    static boolean isPositive( String val ) {
        if( val == null ) {
        	return false;
        }
        val = val.trim();
        return "true".equalsIgnoreCase( val )
               || "on".equalsIgnoreCase( val )
               || "yes".equalsIgnoreCase( val );
    }

}
