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
package com.wikantik.rest;

import com.wikantik.api.frontmatter.FrontmatterParser;
import com.wikantik.api.pagegraph.PageType;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.auth.apikeys.ApiKeyPrincipalRequest;
import com.wikantik.auth.apikeys.ApiKeyService;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Set;
import java.util.stream.Collectors;

/**
 * The limit a calling program's record may set beside its scope: pages of one type only (SA-125). For such a caller any
 * other page, one without a type included, is a page that is not there. Access rules and private clusters apply on top.
 *
 * <p>The type is read from the page's current text, not from the structural index: a save is seen at once, and a page
 * whose type cannot be told is hidden.</p>
 */
final class ProgramPageLimit {

    private static final Logger LOG = LogManager.getLogger( ProgramPageLimit.class );

    private ProgramPageLimit() {
    }

    /** The page type the caller is limited to, as its record stores it; null for a caller without such a limit. */
    static String of( final HttpServletRequest request ) {
        return request.getAttribute( ApiKeyPrincipalRequest.ATTR_API_KEY_RECORD ) instanceof ApiKeyService.Record caller
                && caller.isService() ? caller.service().pageType() : null;
    }

    /** True when the caller's limit keeps {@code pageName} from it. The page's text is read only for a limited caller. */
    static boolean excludes( final RestServletBase servlet, final HttpServletRequest request, final String pageName ) {
        final String limit = of( request );
        if ( limit == null ) {
            return false;
        }
        try {
            return isOtherType( limit, servlet.getSubsystems().page().pages().getPureText( pageName, PageProvider.LATEST_VERSION ) );
        } catch ( final RuntimeException e ) {
            LOG.warn( "The type of page {} could not be read; it is hidden from a limited program: {}", pageName, e.getMessage(), e );
            return true;
        }
    }

    /** Those of {@code pageNames} the caller's limit leaves it. */
    static Set< String > allowed( final RestServletBase servlet, final HttpServletRequest request, final Set< String > pageNames ) {
        return of( request ) == null ? pageNames
                : pageNames.stream().filter( name -> !excludes( servlet, request, name ) ).collect( Collectors.toSet() );
    }

    /** As {@link #excludes}, for the current text of a page already in hand. */
    static boolean excludesText( final HttpServletRequest request, final String currentText ) {
        final String limit = of( request );
        return limit != null && isOtherType( limit, currentText );
    }

    private static boolean isOtherType( final String limit, final String text ) {
        final PageType type = PageType.fromFrontmatter( FrontmatterParser.parse( text ).metadata().get( "type" ) );
        return type == PageType.UNKNOWN || !type.asFrontmatterValue().equals( limit );
    }
}
