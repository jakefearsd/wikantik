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
package com.wikantik.citation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.wikantik.api.core.Context;
import com.wikantik.api.pagegraph.StructuralIndexService;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class CitationLinkRenderingFilterTest {

    @Test
    void rewritesCiteHrefToWikiSlug() throws Exception {
        final StructuralIndexService idx = mock( StructuralIndexService.class );
        when( idx.resolveSlugFromCanonicalId( "abc123" ) ).thenReturn( Optional.of( "Deploy" ) );
        final CitationLinkRenderingFilter f = new CitationLinkRenderingFilter( idx );
        final String html = "<p><a href=\"cite://abc123/Rollback%20Steps\">claim</a></p>";
        final String out = f.postTranslate( mock( Context.class ), html );
        assertTrue( out.contains( "href=\"/wiki/Deploy" ) );
        assertTrue( out.contains( "wiki-citation" ) );
        assertFalse( out.contains( "cite://" ) );
    }

    @Test
    void stripsTitleSpanSoTargetContentDoesNotLeakToReaders() throws Exception {
        final StructuralIndexService idx = mock( StructuralIndexService.class );
        when( idx.resolveSlugFromCanonicalId( "abc123" ) ).thenReturn( Optional.of( "Deploy" ) );
        final CitationLinkRenderingFilter f = new CitationLinkRenderingFilter( idx );
        // Flexmark renders the link title (the verbatim cited span) into title="...".
        final String html = "<p><a href=\"cite://abc123/Rollback%20Steps\" "
            + "title=\"drain the queue before rollback\">claim</a></p>";
        final String out = f.postTranslate( mock( Context.class ), html );
        assertTrue( out.contains( "href=\"/wiki/Deploy" ) );
        assertTrue( out.contains( "wiki-citation" ) );
        assertFalse( out.contains( "cite://" ) );
        // The verbatim span (target-page content) must be gone — no title attribute survives.
        assertFalse( out.contains( "title=" ), "title span must be stripped" );
        assertFalse( out.contains( "drain the queue before rollback" ) );
    }

    @Test
    void unknownTargetGetsMissingClassAndDoesNotThrow() throws Exception {
        final StructuralIndexService idx = mock( StructuralIndexService.class );
        when( idx.resolveSlugFromCanonicalId( "gone" ) ).thenReturn( Optional.empty() );
        final CitationLinkRenderingFilter f = new CitationLinkRenderingFilter( idx );
        final String out = f.postTranslate( mock( Context.class ), "<a href=\"cite://gone\">c</a>" );
        assertTrue( out.contains( "wiki-citation-missing" ) );
    }

    /**
     * cite:// targets are resolved against the live structural index on every render (a renamed or newly created
     * target changes the href), and that resolution is not covered by the render-cache eviction on save. A rewritten
     * render must therefore keep out of the principal-less HTML cache.
     */
    @Test
    void aRenderWithCitationsIsFlaggedUncacheable() throws Exception {
        final StructuralIndexService idx = mock( StructuralIndexService.class );
        when( idx.resolveSlugFromCanonicalId( "abc123" ) ).thenReturn( Optional.of( "Deploy" ) );
        final CitationLinkRenderingFilter f = new CitationLinkRenderingFilter( idx );
        final Context ctx = mock( Context.class );
        f.postTranslate( ctx, "<p><a href=\"cite://abc123\">claim</a></p>" );
        verify( ctx ).setVariable( Context.VAR_RENDER_UNCACHEABLE, Boolean.TRUE );
    }

    @Test
    void aRenderWithoutCitationsStaysCacheable() throws Exception {
        final CitationLinkRenderingFilter f = new CitationLinkRenderingFilter( mock( StructuralIndexService.class ) );
        final Context ctx = mock( Context.class );
        f.postTranslate( ctx, "<p><a href=\"/wiki/Deploy\">plain</a></p>" );
        verify( ctx, never() ).setVariable( eq( Context.VAR_RENDER_UNCACHEABLE ), any() );
    }

    @Test
    void headingAnchorMatchesThePageViewSlug() throws Exception {
        final StructuralIndexService idx = mock( StructuralIndexService.class );
        when( idx.resolveSlugFromCanonicalId( "abc123" ) ).thenReturn( Optional.of( "Deploy" ) );
        final CitationLinkRenderingFilter f = new CitationLinkRenderingFilter( idx );
        final String out = f.postTranslate( mock( Context.class ),
            "<a href=\"cite://abc123/Setup%20%26%20Config\">c</a><a href=\"cite://abc123/-Edge-\">d</a>" );
        assertTrue( out.contains( "href=\"/wiki/Deploy#setup-config\"" ), out );
        assertTrue( out.contains( "href=\"/wiki/Deploy#edge\"" ), out );
    }
}
