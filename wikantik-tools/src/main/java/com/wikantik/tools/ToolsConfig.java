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
package com.wikantik.tools;

import com.wikantik.util.LayeredProperties;
import com.wikantik.util.BaseUrlResolver;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Properties;

/**
 * Loads OpenAPI tool-server configuration from classpath properties files.
 *
 * <p>Defaults live in {@code /wikantik-tools.properties} inside the JAR. An optional
 * override file with the same name in the operator's settings folder is overlaid on top, so operators can
 * configure keys and CIDR allowlists without code changes.</p>
 */
public class ToolsConfig {

    private static final Logger LOG = LogManager.getLogger( ToolsConfig.class );
    private static final String RESOURCE_NAME = "wikantik-tools.properties";

    private final Properties props;
    private String internalBaseUrl;

    public ToolsConfig() {
        final ClassLoader own = ToolsConfig.class.getClassLoader();
        props = LayeredProperties.load( RESOURCE_NAME, own, own == null ? null : own.getParent(),
                Thread.currentThread().getContextClassLoader() );
    }

    /** Package-private constructor for testing with pre-built properties. */
    ToolsConfig( final Properties properties ) {
        this.props = properties;
    }

    public String allowedCidrs() {
        final String cidrs = props.getProperty( "tools.access.allowedCidrs" );
        return cidrs != null && !cidrs.isBlank() ? cidrs.strip() : null;
    }

    /**
     * When no API keys and no CIDR allowlist are configured, the filter fails closed
     * unless {@code tools.access.allowUnrestricted=true} is set. Defaults to {@code false}.
     */
    public boolean allowUnrestricted() {
        final String raw = props.getProperty( "tools.access.allowUnrestricted" );
        return raw != null && Boolean.parseBoolean( raw.strip() );
    }

    public int rateLimitGlobal() {
        return intProperty( "tools.ratelimit.global", 0 );
    }

    public int rateLimitPerClient() {
        return intProperty( "tools.ratelimit.perClient", 0 );
    }

    /**
     * Public base URL used to build citation links in tool responses. When null,
     * callers should fall back to the request's own scheme/host.
     */
    public String publicBaseUrl() {
        final String raw = props.getProperty( "wikantik.public.baseURL" );
        return raw != null && !raw.isBlank() ? raw.strip() : null;
    }

    /** Takes the inside address for programs from the wiki's own settings; this file has no copy of it. */
    ToolsConfig withInternalBaseUrlOf( final Properties wikiSettings ) {
        internalBaseUrl = BaseUrlResolver.internal( wikiSettings ).orElse( null );
        return this;
    }

    /** The base URL the OpenAPI document gives programs: the inside address, else the public one, else null. */
    String programBaseUrl() {
        return internalBaseUrl != null ? internalBaseUrl : publicBaseUrl();
    }

    private int intProperty( final String key, final int defaultValue ) {
        final String val = props.getProperty( key );
        if ( val == null || val.isBlank() ) {
            return defaultValue;
        }
        try {
            return Integer.parseInt( val.strip() );
        } catch ( final NumberFormatException e ) {
            LOG.warn( "Invalid integer for '{}': '{}'", key, val );
            return defaultValue;
        }
    }
}
