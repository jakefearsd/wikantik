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

import com.wikantik.api.core.Context;
import com.wikantik.api.core.ContextEnum;
import com.wikantik.api.exceptions.PluginException;
import com.wikantik.api.plugin.Plugin;
import com.wikantik.featured.FeaturedPage;
import com.wikantik.featured.FeaturedSelection;
import com.wikantik.featured.FeaturedWiringHelper;
import com.wikantik.util.TextUtil;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.List;
import java.util.Map;

/**
 * Renders the curated or engagement-ranked Featured list as an HTML list of page links.
 *
 * <p>Parameter {@code max} (default 10, capped at 25). HTML is built here, with titles and summaries escaped,
 * so a page title can never inject Markdown or plugin syntax. Never throws into the page render: a failure
 * logs a warning and renders nothing.
 *
 * <pre>[{FeaturedPages max=8}]</pre>
 */
public class FeaturedPages implements Plugin {

    private static final Logger LOG = LogManager.getLogger( FeaturedPages.class );

    /** Parameter name for the maximum number of pages. */
    public static final String PARAM_MAX = "max";

    @Override
    public String execute( final Context context, final Map< String, String > params ) throws PluginException {
        final FeaturedSelection selection = FeaturedWiringHelper.serviceOf( context.getEngine() );
        if ( selection == null ) {
            return "";
        }
        final List< FeaturedPage > pages;
        try {
            final int requested = TextUtil.parseIntParameter( params.get( PARAM_MAX ), FeaturedSelection.DEFAULT_MAX );
            final int max = requested < 1 ? FeaturedSelection.DEFAULT_MAX : requested;
            pages = selection.select( max );
        } catch ( final RuntimeException e ) {
            LOG.warn( "FeaturedPages: selection failed on page '{}', rendering nothing: {}",
                    context.getPage() == null ? null : context.getPage().getName(), e.getMessage(), e );
            return "";
        }
        if ( pages.isEmpty() ) {
            return "";
        }
        final StringBuilder sb = new StringBuilder( "<ul class=\"featured-pages\">\n" );
        for ( final FeaturedPage p : pages ) {
            sb.append( "<li><a class=\"wikipage\" href=\"" )
              .append( TextUtil.escapeHtml( context.getURL( ContextEnum.PAGE_VIEW.getRequestContext(), p.slug() ) ) )
              .append( "\">" ).append( TextUtil.escapeHtml( p.title() ) ).append( "</a>" );
            if ( p.summary() != null && !p.summary().isBlank() ) {
                sb.append( " — " ).append( TextUtil.escapeHtml( p.summary() ) );
            }
            sb.append( "</li>\n" );
        }
        return sb.append( "</ul>" ).toString();
    }
}
