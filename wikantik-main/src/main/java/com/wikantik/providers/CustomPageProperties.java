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
package com.wikantik.providers;

import com.wikantik.api.core.Page;
import com.wikantik.util.TextUtil;
import org.apache.commons.lang3.StringUtils;

import java.io.IOException;
import java.util.Enumeration;
import java.util.Map;
import java.util.Properties;

/**
 * Custom page properties (page attributes whose name starts with {@code @}) as the file providers store
 * them: which attributes are collected, which stored properties are copied back onto a page, and the
 * limits a set of them must respect. Split out of {@link AbstractFileProvider}, whose protected hook
 * methods delegate here.
 *
 * <p>Invariant: the limits are per instance (never static), so several engines in one JVM each keep the
 * limits of their own configuration.
 */
final class CustomPageProperties {

    private int maxPropLimit = AbstractFileProvider.DEFAULT_MAX_PROPLIMIT;
    private int maxPropKeyLength = AbstractFileProvider.DEFAULT_MAX_PROPKEYLENGTH;
    private int maxPropValueLength = AbstractFileProvider.DEFAULT_MAX_PROPVALUELENGTH;

    /** Reads the three limits from the wiki properties, keeping the defaults for any that are absent. */
    void configure( final Properties properties ) {
        maxPropLimit = TextUtil.getIntegerProperty( properties, AbstractFileProvider.PROP_CUSTOMPROP_MAXLIMIT,
                                                    AbstractFileProvider.DEFAULT_MAX_PROPLIMIT );
        maxPropKeyLength = TextUtil.getIntegerProperty( properties, AbstractFileProvider.PROP_CUSTOMPROP_MAXKEYLENGTH,
                                                        AbstractFileProvider.DEFAULT_MAX_PROPKEYLENGTH );
        maxPropValueLength = TextUtil.getIntegerProperty( properties, AbstractFileProvider.PROP_CUSTOMPROP_MAXVALUELENGTH,
                                                          AbstractFileProvider.DEFAULT_MAX_PROPVALUELENGTH );
    }

    void setLimits( final int maxPropLimit, final int maxPropKeyLength, final int maxPropValueLength ) {
        this.maxPropLimit = maxPropLimit;
        this.maxPropKeyLength = maxPropKeyLength;
        this.maxPropValueLength = maxPropValueLength;
    }

    /** Copies every stored property except author, change note and view count onto the page as an attribute. */
    static void applyTo( final Page page, final Properties properties ) {
        final Enumeration< ? > propertyNames = properties.propertyNames();
        while( propertyNames.hasMoreElements() ) {
            final String key = ( String )propertyNames.nextElement();
            if( !Page.AUTHOR.equals( key ) && !Page.CHANGENOTE.equals( key ) && !Page.VIEWCOUNT.equals( key ) ) {
                page.setAttribute( key, properties.get( key ) );
            }
        }
    }

    /** The page attributes whose name starts with "@" and whose value is not null, as string properties. */
    static Properties collectFrom( final Page page ) {
        final Properties customProperties = new Properties();
        if( page != null ) {
            final Map< String, Object > atts = page.getAttributes();
            for( final Map.Entry< String, Object > entry : atts.entrySet() ) {
                final String key = entry.getKey();
                final Object value = entry.getValue();
                if( key.startsWith( "@" ) && value != null ) {
                    customProperties.put( key, value.toString() );
                }
            }

        }
        return customProperties;
    }

    /**
     * Default validation, validates that key and value is ASCII <code>StringUtils.isAsciiPrintable()</code> and within the
     * configured lengths and count. See https://issues.apache.org/jira/browse/JSPWIKI-856
     *
     * @param customProperties the custom page properties being added
     */
    void validate( final Properties customProperties ) throws IOException {
        // Default validation rules
        if( customProperties == null || customProperties.isEmpty() ) {
            return;
        }
        if( customProperties.size() > maxPropLimit ) {
            throw new IOException( "Too many custom properties. You are adding " + customProperties.size() + ", but max limit is " + maxPropLimit );
        }
        final Enumeration< ? > propertyNames = customProperties.propertyNames();
        while( propertyNames.hasMoreElements() ) {
            final String key = ( String )propertyNames.nextElement();
            final String value = ( String )customProperties.get( key );
            validateEntry( key, value );
        }
    }

    /** Validates a single key/value pair: ASCII-printable and within the configured length limits. */
    private void validateEntry( final String key, final String value ) throws IOException {
        if( key.length() > maxPropKeyLength ) {
            throw new IOException( "Custom property key " + key + " is too long. Max allowed length is " + maxPropKeyLength );
        }
        if( !StringUtils.isAsciiPrintable( key ) ) {
            throw new IOException( "Custom property key " + key + " is not simple ASCII!" );
        }
        if( value == null ) {
            return;
        }
        if( value.length() > maxPropValueLength ) {
            throw new IOException( "Custom property key " + key + " has value that is too long. Value=" + value + ". Max allowed length is " + maxPropValueLength );
        }
        if( !StringUtils.isAsciiPrintable( value ) ) {
            throw new IOException( "Custom property key " + key + " has value that is not simple ASCII! Value=" + value );
        }
    }
}
