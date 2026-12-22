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

import com.wikantik.parser.markdown.ReaderText;
import com.wikantik.api.core.Context;
import com.wikantik.api.core.ContextEnum;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.PluginException;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.plugin.Plugin;
import com.wikantik.auth.AuthorizationManager;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.wikantik.auth.permissions.PermissionFactory;
import com.wikantik.auth.subsystem.AuthSubsystemBridge;
import com.wikantik.page.subsystem.PageSubsystemBridge;
import com.wikantik.preferences.Preferences;
import com.wikantik.util.HttpUtil;
import com.wikantik.util.TextUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.ResourceBundle;


/**
 *  Inserts page contents.  Muchos thanks to Scott Hurlbert for the initial code.
 *
 *  <p>Parameters : </p>
 *  <ul>
 *  <li><b>page</b> - the name of the page to be inserted</li>
 *  <li><b>style</b> - the style to use</li>
 *  <li><b>maxlength</b> - the maximum length of the page to be inserted (page contents)</li>
 *  <li><b>class</b> - the class to use</li>
 *  <li><b>section</b> - the section of the page that has to be inserted (separated by "----"</li>
 *  <li><b>default</b> - the text to insert if the requested page does not exist</li>
 *  </ul>
 *
 *  @since 2.1.37
 */
public class InsertPage implements Plugin {

    private static final Logger LOG = LogManager.getLogger( InsertPage.class );

    /** Parameter name for setting the page.  Value is <tt>{@value}</tt>. */
    public static final String PARAM_PAGENAME  = "page";
    /** Parameter name for setting the style.  Value is <tt>{@value}</tt>. */
    public static final String PARAM_STYLE     = "style";
    /** Parameter name for setting the maxlength.  Value is <tt>{@value}</tt>. */
    public static final String PARAM_MAXLENGTH = "maxlength";
    /** Parameter name for setting the class.  Value is <tt>{@value}</tt>. */
    public static final String PARAM_CLASS     = "class";
    /** Parameter name for setting the show option.  Value is <tt>{@value}</tt>. */
    public static final String PARAM_SHOW   = "show";
    /** Parameter name for setting the section.  Value is <tt>{@value}</tt>. */
    public static final String PARAM_SECTION   = "section";
    /** Parameter name for setting the default.  Value is <tt>{@value}</tt>. */
    public static final String PARAM_DEFAULT   = "default";

    private static final String DEFAULT_STYLE = "";

    private static final String ONCE_COOKIE = "JSPWiki.Once.";

    /** This attribute is stashed in the WikiContext to make sure that we don't have circular references. */
    public static final String ATTR_RECURSE    = "com.wikantik.plugin.InsertPage.recurseCheck";

    /**
     *  {@inheritDoc}
     */
    @Override
    public String execute( final Context context, final Map<String, String> params ) throws PluginException {
        final String includedPage = TextUtil.replaceEntities( params.get( PARAM_PAGENAME ) );
        if ( includedPage == null ) {
            return errorSpan( "You have to define a page!" );
        }

        final Engine engine = context.getEngine();
        // What is inserted depends on whether the viewer may view the included page, so the render must stay out of the
        // shared, principal-less caches (PluginContent flags every executed plugin; this keeps the guarantee local).
        context.setVariable( Context.VAR_VIEWER_SENSITIVE, Boolean.TRUE );
        final Page page;
        try {
            page = resolvePage( engine, includedPage );
        } catch ( final ProviderException e ) {
            LOG.warn( "InsertPage could not resolve '{}': {}", includedPage, e.getMessage() );
            return errorSpan( "Page could not be found by the page provider." );
        }

        if ( page == null ) {
            return missingPageMarkup( context, includedPage, params.get( PARAM_DEFAULT ) );
        }

        final List< String > recursionStack = currentRecursionStack( context );
        if ( recursionStack.contains( page.getName() ) ) {
            return errorSpan( "Error: Circular reference - you can't include a page in itself!" );
        }

        if ( !hasViewPermission( engine, context, page ) ) {
            return errorSpan( "You do not have permission to view this included page." );
        }

        final boolean showOnce = "once".equals( params.get( PARAM_SHOW ) );
        final String cookieName = showOnce ? showOnceCookieName( page ) : "";
        if ( showOnce && HttpUtil.retrieveCookieValue( context.getHttpRequest(), cookieName ) != null ) {
            return "";  // silent exit
        }

        pushRecursionMarker( context, recursionStack, page );
        try {
            return renderIncludedPage( engine, context, page, params, includedPage, showOnce, cookieName );
        } finally {
            popRecursionMarker( context, recursionStack, page );
        }
    }

    // ---- Guards and lookup helpers ----

    private static String errorSpan( final String message ) {
        return "<span class=\"error\">" + message + "</span>";
    }

    private static Page resolvePage( final Engine engine, final String includedPage ) throws ProviderException {
        final String pageName = engine.getFinalPageName( includedPage );
        return PageSubsystemBridge.fromLegacyEngine( engine ).pages().getPage(
            Objects.requireNonNullElse( pageName, includedPage ) );
    }

    private static boolean hasViewPermission( final Engine engine, final Context context, final Page page ) {
        final AuthorizationManager mgr = AuthSubsystemBridge.fromLegacyEngine( engine ).authorization();
        return mgr.isPermitted( context.getWikiSession(), PermissionFactory.getPagePermission( page, "view" ) );
    }

    private static String showOnceCookieName( final Page page ) {
        return ONCE_COOKIE + TextUtil.urlEncodeUTF8( page.getName() ).replaceAll( "\\+", "%20" );
    }

    private static String missingPageMarkup( final Context context, final String includedPage, final String defaultstr ) {
        if ( defaultstr != null ) return defaultstr;
        final String editUrl = context.getURL( ContextEnum.PAGE_EDIT.getRequestContext(), includedPage );
        return "There is no page called '" + includedPage + "'.  Would you like to "
             + "<a href=\"" + editUrl + "\">create it?</a>";
    }

    // ---- Recursion stack management ----

    @SuppressWarnings( "unchecked" )
    private static List< String > currentRecursionStack( final Context context ) {
        final List< String > prior = context.getVariable( ATTR_RECURSE );
        return prior != null ? prior : new ArrayList<>();
    }

    private static void pushRecursionMarker( final Context context, final List< String > stack, final Page page ) {
        stack.add( page.getName() );
        context.setVariable( ATTR_RECURSE, stack );
    }

    private static void popRecursionMarker( final Context context, final List< String > stack, final Page page ) {
        stack.remove( page.getName() );
        context.setVariable( ATTR_RECURSE, stack );
    }

    // ---- Render ----

    private static String renderIncludedPage(
            final Engine engine,
            final Context context,
            final Page page,
            final Map< String, String > params,
            final String includedPage,
            final boolean showOnce,
            final String cookieName ) throws PluginException {
        final ResourceBundle rb = Preferences.getBundle( context, Plugin.CORE_PLUGINS_RESOURCEBUNDLE );
        final String clazz = TextUtil.replaceEntities( params.get( PARAM_CLASS ) );
        final String styleParam = TextUtil.replaceEntities( params.get( PARAM_STYLE ) );
        final String style = styleParam != null ? styleParam : DEFAULT_STYLE;
        final int section = TextUtil.parseIntParameter( params.get( PARAM_SECTION ), -1 );
        final int maxlenParam = TextUtil.parseIntParameter( params.get( PARAM_MAXLENGTH ), -1 );
        final int maxlen = maxlenParam < 0 ? Integer.MAX_VALUE : maxlenParam;

        final Context includedContext = context.clone();
        // Private copy as page AND real page: ACL lines in the inserted text are applied to the real
        // page and must not be written onto the host page object.
        final Page scoped = page.clone();
        includedContext.setPage( scoped );
        includedContext.setRealPage( scoped );

        // Sections and the length cut are taken from the text a reader sees: a ---- or the cut inside a %%comment%% would
        // otherwise leave half of it open, and shown.
        String pageData = ReaderText.withoutComments( PageSubsystemBridge.fromLegacyEngine( engine ).pages().getPureText( page ) );
        if ( section != -1 ) {
            try {
                pageData = TextUtil.getSection( pageData, section );
            } catch ( final IllegalArgumentException e ) {
                throw new PluginException( e.getMessage(), e );
            }
        }

        String moreLink = "";
        if ( pageData.length() > maxlen ) {
            pageData = pageData.substring( 0, maxlen ) + " ...";
            moreLink = "<p><a href=\""
                + context.getURL( ContextEnum.PAGE_VIEW.getRequestContext(), includedPage )
                + "\">" + rb.getString( "insertpage.more" ) + "</a></p>";
        }

        final StringBuilder res = new StringBuilder();
        res.append( "<div class=\"inserted-page " );
        if ( clazz != null ) res.append( clazz );
        if ( !DEFAULT_STYLE.equals( style ) ) res.append( "\" style=\"" ).append( style );
        if ( showOnce ) res.append( "\" data-once=\"" ).append( cookieName );
        res.append( "\" >" );
        res.append( com.wikantik.render.subsystem.RenderingSubsystemBridge.fromLegacyEngine( engine ).renderingManager().textToHTML( includedContext, pageData ) );
        res.append( moreLink );
        res.append( "</div>" );
        return res.toString();
    }

}
