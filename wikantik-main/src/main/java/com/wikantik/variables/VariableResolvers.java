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
package com.wikantik.variables;

import com.wikantik.api.core.Context;
import com.wikantik.api.core.Page;
import com.wikantik.api.managers.AttachmentManager;
import com.wikantik.api.managers.PageManager;
import com.wikantik.core.subsystem.CoreSubsystemBridge;
import com.wikantik.filters.FilterManager;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Properties;

/**
 * The ordered {@link DefaultVariableManager.VariableResolver} chain used by {@link DefaultVariableManager}.
 *
 * <p>Each resolver reads one source and returns {@code null} to pass the name on to the next. The order is
 * part of the contract, because an earlier source shadows a later one:
 * system variables, context variables, page attributes, real-page attributes, wiki properties, and finally
 * the empty defaults for {@code error} and {@code msg}.
 *
 * <p>Session attributes and HTTP request parameters are deliberately NOT resolvers. Variables are expanded
 * into page content at parse time, the result is cached for every viewer, and the value is inserted as HTML:
 * a request parameter ({@code [{$msg}]} with {@code ?msg=<script>...}) injected content for everyone, and a
 * session attribute leaked one viewer's state into the shared render.
 *
 * <p>Logs under {@link DefaultVariableManager}'s logger so existing log configuration keeps working.
 */
final class VariableResolvers {

    private static final Logger LOG = LogManager.getLogger( DefaultVariableManager.class );

    private final PageManager pageManager;
    private final AttachmentManager attachmentManager;
    private final FilterManager filterManager;

    private VariableResolvers( final PageManager pageManager, final AttachmentManager attachmentManager,
                               final FilterManager filterManager ) {
        this.pageManager = pageManager;
        this.attachmentManager = attachmentManager;
        this.filterManager = filterManager;
    }

    /**
     * Builds the resolver chain in resolution order. Any manager may be {@code null}, in which case
     * {@link SystemVariables} falls back to the {@code context.getEngine()} lookup.
     */
    static List<DefaultVariableManager.VariableResolver> chain( final PageManager pageManager,
                                                                final AttachmentManager attachmentManager,
                                                                final FilterManager filterManager ) {
        final VariableResolvers r = new VariableResolvers( pageManager, attachmentManager, filterManager );
        return List.of(
            r::resolveSystemVariable,
            r::resolveContextVariable,
            r::resolvePageAttribute,
            r::resolveRealPageAttribute,
            r::resolveWikiProperty,
            r::resolveDefaultEmpty );
    }

    /**
     * 1. System variables — reflection on {@link SystemVariables} (getXxx methods). Uses the lower-cased name for
     * method lookup (variables are case-insensitive). An unknown name yields {@code null} (try the next resolver);
     * any other failure is logged and yields {@code ""} so a broken getter hides the variable rather than the page.
     */
    private String resolveSystemVariable( final String lowerName, final String originalName, final Context context ) {
        try {
            final DefaultVariableManager.SystemVariables sysvars = new DefaultVariableManager.SystemVariables( context, pageManager, attachmentManager, filterManager );
            final String methodName = "get" + Character.toUpperCase( lowerName.charAt( 0 ) ) + lowerName.substring( 1 );
            final Method method = sysvars.getClass().getMethod( methodName );
            return ( String ) method.invoke( sysvars );
        } catch( final NoSuchMethodException e ) {
            // An unknown variable name is the normal not-a-system-variable path.
            LOG.debug( "No system variable getter for '{}': {}", lowerName, e.getMessage() );
            return null;
        } catch( final Exception e ) {
            LOG.info( "Interesting exception: cannot fetch variable value", e );
            return "";
        }
    }

    /** 2. Context variables — {@code context.getVariable(varName)}; the original name gives a case-sensitive lookup. */
    private String resolveContextVariable( final String lowerName, final String originalName, final Context context ) {
        final Object val = context.getVariable( originalName );
        return val != null ? val.toString() : null;
    }

    /** 3. Page attributes — {@code context.getPage().getAttribute(varName)}, case-sensitive on the original name. */
    private String resolvePageAttribute( final String lowerName, final String originalName, final Context context ) {
        return attributeOf( context.getPage(), originalName );
    }

    /** 4. Real page attributes — {@code context.getRealPage().getAttribute(varName)}, case-sensitive on the original name. */
    private String resolveRealPageAttribute( final String lowerName, final String originalName, final Context context ) {
        return attributeOf( context.getRealPage(), originalName );
    }

    private static String attributeOf( final Page page, final String name ) {
        if( page != null ) {
            final Object metadata = page.getAttribute( name );
            if( metadata != null ) {
                return DefaultVariableManager.metadataToString( metadata );
            }
        }
        return null;
    }

    /**
     * 5. Wiki properties — {@code engine.getWikiProperties()}, only for the "wikantik." prefix, looked up by the
     * original name (preserves the original casing behavior).
     *
     * <p>SECURITY: page markup like {@code [{$wikantik.connectors.crypto.key}]} is authored
     * by any editor and rendered for any viewer, so a blanket "wikantik.*" open
     * door exposes the OIDC client secret, the connector-credential AES key, the
     * SCIM token, the SAML keystore passwords and the DB password to anyone who
     * can save or read a page. Deny any secret-bearing property name; everything
     * else (base URL, app name, feature flags) still resolves.
     */
    private String resolveWikiProperty( final String lowerName, final String originalName, final Context context ) {
        if( originalName.startsWith( "wikantik." ) ) {
            if ( DefaultVariableManager.isSecretProperty( originalName ) ) {
                LOG.warn( "Refused to expand a secret-bearing property through wiki markup: {}", originalName );
                return null;
            }
            final Properties wikiProps = CoreSubsystemBridge.fromLegacyEngine( context.getEngine() ).properties().asProperties();
            return wikiProps.getProperty( originalName );
        }
        return null;
    }

    /** 6. Default empty values for the well-known "error" and "msg" variables (case-sensitive, original name). */
    private String resolveDefaultEmpty( final String lowerName, final String originalName, final Context context ) {
        return ( VariableManager.VAR_ERROR.equals( originalName )
                 || VariableManager.VAR_MSG.equals( originalName ) ) ? "" : null;
    }
}
