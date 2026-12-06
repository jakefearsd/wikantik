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
package com.wikantik.render;

import com.wikantik.StringTransmutator;
import com.wikantik.api.core.Context;
import com.wikantik.api.core.Engine;
import com.wikantik.api.exceptions.FilterException;
import com.wikantik.api.livevalues.LiveValues;
import com.wikantik.filters.FilterManager;
import com.wikantik.parser.MarkupParser;
import com.wikantik.parser.RenderDepth;
import com.wikantik.parser.WikiDocument;
import org.apache.commons.lang3.time.StopWatch;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.util.function.BiFunction;
import java.util.function.Supplier;

/**
 * The render path of {@link DefaultRenderingManager} that takes caller-supplied link hooks (and may parse without
 * rendering): pre-translate filters, parse with the hooks, render, post-translate filters. It never touches a render
 * cache and never resolves server-fence placeholders; it only counts as a render level, so a drawing is spliced in
 * solely by the outermost cached render. The parser and renderer are the manager's, handed in as functions. It logs
 * under the manager's logger name.
 */
final class LinkHookRender {

    /** Renders a parsed document to HTML (the manager's {@code getHTML(Context, WikiDocument)}). */
    @FunctionalInterface
    interface HtmlRenderer {
        String render( Context context, WikiDocument doc ) throws IOException;
    }

    private static final Logger LOG = LogManager.getLogger( DefaultRenderingManager.class );

    private final Engine engine;
    private final FilterManager filterManager;
    private final Supplier< LiveValues > liveValues;
    private final BiFunction< Context, String, MarkupParser > parserFactory;
    private final HtmlRenderer htmlRenderer;

    LinkHookRender( final Engine engine,
                    final FilterManager filterManager,
                    final Supplier< LiveValues > liveValues,
                    final BiFunction< Context, String, MarkupParser > parserFactory,
                    final HtmlRenderer htmlRenderer ) {
        this.engine = engine;
        this.filterManager = filterManager;
        this.liveValues = liveValues;
        this.parserFactory = parserFactory;
        this.htmlRenderer = htmlRenderer;
    }

    String render( final Context context,
                   final String pagedata,
                   final StringTransmutator localLinkHook,
                   final StringTransmutator extLinkHook,
                   final StringTransmutator attLinkHook,
                   final boolean parseAccessRules,
                   final boolean justParse ) {
        if( pagedata == null ) {
            // LOG.error justified: a null page body is a caller bug the request cannot recover from
            LOG.error( "NULL pagedata to textToHTML()" );
            return null;
        }

        String result = "";
        final boolean runFilters = HtmlViewCache.runFilters( context, engine );
        final boolean filtering = runFilters && filterManager != null;

        // Counted as a render level (never resolved here): only textToHTML(Context, String) splices drawings in.
        RenderDepth.enter();
        try {
            final StopWatch sw = new StopWatch();
            sw.start();

            final String filtered = filtering ? filterManager.doPreTranslateFiltering( context, pagedata ) : pagedata;

            final String parsed = DisplayText.forParse( context, filtered, justParse, liveValues.get() );
            final MarkupParser mp = parserFactory.apply( context, parsed );
            mp.addLocalLinkHook( localLinkHook );
            mp.addExternalLinkHook( extLinkHook );
            mp.addAttachmentLinkHook( attLinkHook );

            if( !parseAccessRules ) {
                mp.disableAccessRules();
            }

            final WikiDocument doc = mp.parse();
            //  In some cases it's better just to parse, not to render
            if( !justParse ) {
                result = htmlRenderer.render( context, doc );
                if( filtering ) {
                    result = filterManager.doPostTranslateFiltering( context, result );
                }
            }

            sw.stop();

            LOG.debug( "Page {} rendered, took {}", context.getRealPage().getName(), sw );
        } catch( final IOException e ) {
            // LOG.error justified: the page text could not be scanned, so the request gets no rendering
            LOG.error( "Failed to scan page data: ", e );
        } catch( final FilterException e ) {
            // LOG.error justified: a failing page filter is operator-visible; the result so far is still returned
            LOG.error( "page filter threw exception: ", e );
            // Filter failure is logged; the result computed so far is returned.
        } finally {
            RenderDepth.leave();
        }

        return result;
    }
}
