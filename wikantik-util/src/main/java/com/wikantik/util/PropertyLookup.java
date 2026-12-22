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

import java.io.File;
import java.io.IOException;
import java.util.NoSuchElementException;
import java.util.Properties;

/**
 * Typed property lookup behind the {@code TextUtil.get*Property} methods. A Java system property of
 * the same name wins, then an environment variable (dots replaced by underscores), then the supplied
 * {@link Properties}. Stateless; logs under the {@code TextUtil} logger name.
 */
final class PropertyLookup {

    private static final Logger LOG = LogManager.getLogger( TextUtil.class );

    private PropertyLookup() {
    }

    /** System property, else environment variable (dots in {@code key} replaced by underscores); may return null. */
    private static String systemOrEnvironment( final String key ) {
        return System.getProperties().getProperty( key, System.getenv( key.replace( ".", "_" ) ) );
    }

    /** System property, else environment variable, else the supplied properties (not null); may return null. */
    private static String raw( final Properties props, final String key ) {
        final String val = systemOrEnvironment( key );
        return val != null ? val : props.getProperty( key );
    }

    /**
     *  Gets an integer-valued property from a standard Properties list.
     *
     *  Before inspecting the props, we first check if there is a Java System Property with the same name, if it exists we use that value,
     *  if not we check an environment variable with that (almost) same name, almost meaning we replace dots with underscores.
     *
     *  If the value does not exist, or is a non-integer, returns defVal.
     *
     *  @since 2.1.48.
     *  @param props The property set to look through
     *  @param key   The key to look for
     *  @param defVal If the property is not found or is a non-integer, returns this value.
     *  @return The property value as an integer (or defVal).
     */
    static int getIntegerProperty( final Properties props, final String key, final int defVal ) {
        return ValueParsing.parseIntParameter( raw( props, key ), defVal );
    }

    /**
     *  Gets a double property from a standard Properties list, mirroring {@link #getIntegerProperty}:
     *  a matching Java System Property (then an env var with dots replaced by underscores) wins over
     *  the supplied properties, and a null/blank/non-numeric value falls back to {@code defVal}.
     *  Null-safe for {@code props}.
     *
     *  @param props  The property set to look through (may be null).
     *  @param key    The key to look for.
     *  @param defVal The value to return when the property is unset or non-numeric.
     *  @return The property value as a double (or {@code defVal}).
     */
    static double getDoubleProperty( final Properties props, final String key, final double defVal ) {
        String val = systemOrEnvironment( key );
        if( val == null ) {
            val = props == null ? null : props.getProperty( key );
        }
        return ValueParsing.parseDoubleParameter( val, defVal );
    }

    /**
     *  Gets a boolean property from a standard Properties list. Returns the default value, in case the key has not been set.
     *  Before inspecting the props, we first check if there is a Java System Property with the same name, if it exists
     *  we use that value, if not we check an environment variable with that (almost) same name, almost meaning we replace
     *  dots with underscores.
     *  <P>
     *  The possible values for the property are "true"/"false", "yes"/"no", or "on"/"off".  Any value not recognized is always defined
     *  as "false".
     *
     *  @param props   A list of properties to search.
     *  @param key     The property key.
     *  @param defval  The default value to return.
     *
     *  @return True, if the property "key" was set to "true", "on", or "yes".
     *
     *  @since 2.0.11
     */
    static boolean getBooleanProperty( final Properties props, final String key, final boolean defval ) {
        String val = raw( props, key );
        if( val == null ) {
            return defval;
        }

        return ValueParsing.isPositive( val );
    }

    /**
     * Fetches a String property from the set of Properties.  This differs from Properties.getProperty() in a
     * couple of key respects: First, property value is trim()med (so no extra whitespace back and front).
     *
     * Before inspecting the props, we first check if there is a Java System Property with the same name, if it exists
     * we use that value, if not we check an environment variable with that (almost) same name, almost meaning we replace
     * dots with underscores.
     *
     * @param props The Properties to search through
     * @param key   The property key
     * @param defval A default value to return, if the property does not exist.
     * @return The property value.
     * @since 2.1.151
     */
    static String getStringProperty( final Properties props, final String key, final String defval ) {
        String val = raw( props, key );
        if( val == null ) {
            return defval;
        }
        return val.trim();
    }

    /**
     *  Throws an exception if a property is not found.
     *
     *  @param props A set of properties to search the key in.
     *  @param key The key to look for.
     *  @return The required property
     *
     *  @throws NoSuchElementException If the search key is not in the property set.
     *  @since 2.0.26 (on TextUtils, moved To WikiEngine on 2.11.0-M1 and back to TextUtils on 2.11.0-M6)
     */
    static String getRequiredProperty( final Properties props, final String key ) throws NoSuchElementException {
        final String value = getStringProperty( props, key, null );
        if( value == null ) {
            throw new NoSuchElementException( "Required property not found: " + key );
        }
        return value;
    }

    /**
     * {@link #getRequiredProperty(Properties, String)} overload that handles deprecated keys, so that a key and its
     * deprecated counterpart can coexist in a given version of JSPWiki.
     *
     * @param props The Properties to search through
     * @param key The property key
     * @param deprecatedKey the property key being superseeded by key
     * @return The property value.
     */
    static String getRequiredProperty( final Properties props, final String key, final String deprecatedKey ) throws NoSuchElementException {
        final String value = getStringProperty( props, deprecatedKey, null );
        if( value == null || value.isBlank() ) {
            return getRequiredProperty( props, key );
        }
        LOG.warn( "{} is being deprecated and will be removed on a future version, please consider using {} instead " +
                  "in your wikantik[-custom].properties file", deprecatedKey, key );
        return value;
    }

    /**
     *  Fetches a file path property from the set of Properties.
     *
     *  Before inspecting the props, we first check if there is a Java System Property with the same name, if it exists we use that value,
     *  if not we check an environment variable with that (almost) same name, almost meaning we replace dots with underscores.
     *
     *  If the implementation fails to create the canonical path it just returns the original value of the property which is a bit doggy.
     *  A blank or missing property falls back to {@code defval}, which must then not be {@code null}.
     *
     *  @param props The Properties to search through
     *  @param key   The property key
     *  @param defval A default value to return, if the property does not exist.
     *  @return the canonical path of the file or directory being referenced
     *  @since 2.10.1
     */
    static String getCanonicalFilePathProperty( final Properties props, final String key, final String defval ) {
        String val = raw( props, key );

        if( val == null || val.isBlank() ) {
            val = defval;
        }

        String result;
        try {
            result = new File( new File( val.trim() ).getCanonicalPath() ).getAbsolutePath();
        } catch( final IOException e ) {
            result = val.trim();
        }
        return result;
    }

}
