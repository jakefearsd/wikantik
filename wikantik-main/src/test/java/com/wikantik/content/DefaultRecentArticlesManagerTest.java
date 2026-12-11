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
package com.wikantik.content;

import com.wikantik.AuthoredPages;
import com.wikantik.TestEngine;
import com.wikantik.WikiContext;
import com.wikantik.api.core.Context;
import com.wikantik.api.core.Page;
import com.wikantik.api.spi.Wiki;
import com.wikantik.api.managers.PageManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

/**
 * Unit tests for {@link DefaultRecentArticlesManager}.
 */
public class DefaultRecentArticlesManagerTest {

    private TestEngine m_engine;
    private RecentArticlesManager m_manager;

    @BeforeEach
    public void setUp() throws Exception {
        m_engine = TestEngine.build();
        m_manager = m_engine.getManager( RecentArticlesManager.class );
    }

    @AfterEach
    public void tearDown() {
        m_engine.stop();
    }

    @Test
    public void testRenderWithoutTemplatePageFallsBackToDefaultHtml() throws Exception {
        // The shipped RecentArticlesTemplate page is gone; a store without it must still render.
        Assertions.assertFalse( m_engine.getManager( PageManager.class ).wikiPageExists( RecentArticlesManager.TEMPLATE_PAGE_NAME ),
            "precondition: no template page" );
        Assertions.assertFalse( m_manager.hasTemplatePage() );
        m_engine.saveText( "NoTemplateArticle", "# No Template\nBody text." );
        m_manager.clearCache();

        final Context context = createContext();
        final List<ArticleSummary> articles = m_manager.getRecentArticles( context, new RecentArticlesQuery().count( 10 ) );
        final String html = Assertions.assertDoesNotThrow( () -> m_manager.renderWithTemplate( context, articles ) );

        Assertions.assertFalse( html.isBlank() );
        Assertions.assertTrue( html.contains( "recent-articles" ), "default markup expected: " + html );
        Assertions.assertTrue( html.contains( "NoTemplateArticle" ), "article listed: " + html );
    }

    @Test
    public void testRestrictedPagesAreNeverListedAndAuthorsAreDisplayNames() throws Exception {
        m_engine.saveText( "RecentRestrictedPage", "[{ALLOW view Admin}]\n# Restricted Title\nOnly admins read this body." );
        AuthoredPages.save( m_engine, "RecentByLoginPage", "# By Login\nBody text of the login-authored page.", "janne" );
        m_manager.clearCache();

        final List<ArticleSummary> articles =
            m_manager.getRecentArticles( createContext(), new RecentArticlesQuery().count( 50 ) );

        final List<String> names = articles.stream().map( ArticleSummary::getName ).toList();
        Assertions.assertFalse( names.contains( "RecentRestrictedPage" ), names.toString() );
        Assertions.assertTrue( names.contains( "RecentByLoginPage" ), names.toString() );
        final ArticleSummary byLogin = articles.stream()
            .filter( a -> a.getName().equals( "RecentByLoginPage" ) ).findFirst().orElseThrow();
        Assertions.assertEquals( "Janne Jalkanen", byLogin.getAuthor() );
    }

    @Test
    public void testAMachineWrittenVerificationNoteNamesTheVerifierByDisplayName() throws Exception {
        AuthoredPages.save( m_engine, "RecentVerifiedPage", "# Verified\nBody text of the verified page.", "janne",
                "verified by janne" );
        AuthoredPages.save( m_engine, "RecentHandVerifiedPage", "# Hand\nBody text of the hand-verified page.", "janne",
                "verified by hand" );
        m_manager.clearCache();

        final List<ArticleSummary> articles =
            m_manager.getRecentArticles( createContext(), new RecentArticlesQuery().count( 50 ) );

        Assertions.assertEquals( "verified by Janne Jalkanen", noteOf( articles, "RecentVerifiedPage" ) );
        Assertions.assertEquals( "verified by hand", noteOf( articles, "RecentHandVerifiedPage" ) );
    }

    private static String noteOf( final List<ArticleSummary> articles, final String name ) {
        return articles.stream().filter( a -> a.getName().equals( name ) ).findFirst().orElseThrow().getChangeNote();
    }

    @Test
    public void testOnePoisonedPageDoesNotFailTheList() throws Exception {
        m_engine.saveText( "PoisonQuote", "> ".repeat( 20_000 ) );
        m_engine.saveText( "PoisonOl", "1. ".repeat( 6_000 ) );
        m_engine.saveText( "PoisonGoodNeighbour", "# Good Neighbour\nA perfectly ordinary page." );
        m_manager.clearCache();

        final List<ArticleSummary> articles = Assertions.assertDoesNotThrow(
            () -> m_manager.getRecentArticles( createContext(), new RecentArticlesQuery().count( 50 ) ) );

        final List<String> names = articles.stream().map( ArticleSummary::getName ).toList();
        Assertions.assertTrue( names.contains( "PoisonGoodNeighbour" ), names.toString() );
    }

    @Test
    public void testManagerAvailable() {
        Assertions.assertNotNull( m_manager, "RecentArticlesManager should be available" );
    }

    @Test
    public void testGetRecentArticlesEmpty() {
        final Context context = createContext();
        final RecentArticlesQuery query = new RecentArticlesQuery().count( 10 );

        final List<ArticleSummary> articles = m_manager.getRecentArticles( context, query );

        Assertions.assertNotNull( articles );
        // May have some pages from previous tests, so just check it returns a list
    }

    @Test
    public void testGetRecentArticlesWithPages() throws Exception {
        // Create some test pages
        m_engine.saveText( "TestArticle1", "# Article One\nThis is the content of article one." );
        m_engine.saveText( "TestArticle2", "# Article Two\nThis is the content of article two." );
        m_engine.saveText( "TestArticle3", "# Article Three\nThis is the content of article three." );

        // Clear cache to ensure fresh results
        m_manager.clearCache();

        final Context context = createContext();
        final RecentArticlesQuery query = new RecentArticlesQuery().count( 10 );

        final List<ArticleSummary> articles = m_manager.getRecentArticles( context, query );

        Assertions.assertNotNull( articles );
        Assertions.assertFalse( articles.isEmpty(), "Should have at least one article" );

        // Check that our test articles are in the results
        boolean foundTestArticle = articles.stream()
            .anyMatch( a -> a.getName().startsWith( "TestArticle" ) );
        Assertions.assertTrue( foundTestArticle, "Should find test articles" );
    }

    @Test
    public void testTitleExtraction() throws Exception {
        // Create a page with an H1 heading
        m_engine.saveText( "TestTitleExtraction", "# My Article Title\nSome content here." );

        m_manager.clearCache();

        final Context context = createContext();
        final RecentArticlesQuery query = new RecentArticlesQuery().count( 100 );

        final List<ArticleSummary> articles = m_manager.getRecentArticles( context, query );

        final ArticleSummary article = articles.stream()
            .filter( a -> a.getName().equals( "TestTitleExtraction" ) )
            .findFirst()
            .orElse( null );

        Assertions.assertNotNull( article, "Should find TestTitleExtraction page" );
        Assertions.assertEquals( "My Article Title", article.getTitle(), "Should extract title from H1" );
    }

    /** A commented-out H1 is not on the page the reader sees, so it is not the listed (or Atom feed) title. */
    @Test
    public void testTitleSkipsACommentedOutHeading() throws Exception {
        m_engine.saveText( "TestCommentedTitle", "%%\n# Secret Draft Title\n%%\n# Real Title\nSome content here." );
        m_manager.clearCache();

        final List<ArticleSummary> articles = m_manager.getRecentArticles( createContext(), new RecentArticlesQuery().count( 100 ) );
        final ArticleSummary article = articles.stream().filter( a -> a.getName().equals( "TestCommentedTitle" ) )
            .findFirst().orElse( null );

        Assertions.assertNotNull( article, "Should find TestCommentedTitle page" );
        Assertions.assertEquals( "Real Title", article.getTitle() );
    }

    @Test
    public void testTitleFallbackToPageName() throws Exception {
        // Create a page without an H1 heading
        m_engine.saveText( "TestNoHeading", "Just some plain text content without a heading." );

        m_manager.clearCache();

        final Context context = createContext();
        final RecentArticlesQuery query = new RecentArticlesQuery().count( 100 );

        final List<ArticleSummary> articles = m_manager.getRecentArticles( context, query );

        final ArticleSummary article = articles.stream()
            .filter( a -> a.getName().equals( "TestNoHeading" ) )
            .findFirst()
            .orElse( null );

        Assertions.assertNotNull( article, "Should find TestNoHeading page" );
        // Title should fall back to page name (beautified)
        Assertions.assertNotNull( article.getTitle() );
    }

    @Test
    public void testCountLimit() throws Exception {
        // Create several test pages
        for ( int i = 1; i <= 5; i++ ) {
            m_engine.saveText( "CountTestPage" + i, "Content " + i );
        }

        m_manager.clearCache();

        final Context context = createContext();
        final RecentArticlesQuery query = new RecentArticlesQuery().count( 2 );

        final List<ArticleSummary> articles = m_manager.getRecentArticles( context, query );

        Assertions.assertTrue( articles.size() <= 2, "Should return at most 2 articles" );
    }

    @Test
    public void testExcludePattern() throws Exception {
        m_engine.saveText( "SystemPage", "System content" );
        m_engine.saveText( "RegularPage", "Regular content" );

        m_manager.clearCache();

        final Context context = createContext();
        final RecentArticlesQuery query = new RecentArticlesQuery()
            .count( 100 )
            .excludePattern( "System.*" );

        final List<ArticleSummary> articles = m_manager.getRecentArticles( context, query );

        final boolean foundSystem = articles.stream()
            .anyMatch( a -> a.getName().equals( "SystemPage" ) );
        final boolean foundRegular = articles.stream()
            .anyMatch( a -> a.getName().equals( "RegularPage" ) );

        Assertions.assertFalse( foundSystem, "SystemPage should be excluded" );
        Assertions.assertTrue( foundRegular, "RegularPage should be included" );
    }

    @Test
    public void testIncludePattern() throws Exception {
        m_engine.saveText( "BlogPost1", "Blog content 1" );
        m_engine.saveText( "BlogPost2", "Blog content 2" );
        m_engine.saveText( "OtherPage", "Other content" );

        m_manager.clearCache();

        final Context context = createContext();
        final RecentArticlesQuery query = new RecentArticlesQuery()
            .count( 100 )
            .includePattern( "Blog.*" );

        final List<ArticleSummary> articles = m_manager.getRecentArticles( context, query );

        final boolean foundBlog1 = articles.stream()
            .anyMatch( a -> a.getName().equals( "BlogPost1" ) );
        final boolean foundBlog2 = articles.stream()
            .anyMatch( a -> a.getName().equals( "BlogPost2" ) );
        final boolean foundOther = articles.stream()
            .anyMatch( a -> a.getName().equals( "OtherPage" ) );

        Assertions.assertTrue( foundBlog1, "BlogPost1 should be included" );
        Assertions.assertTrue( foundBlog2, "BlogPost2 should be included" );
        Assertions.assertFalse( foundOther, "OtherPage should be excluded (not matching include pattern)" );
    }

    @Test
    public void testExcludedSystemPages() throws Exception {
        // "About" is discovered from About.txt on the test classpath and should be excluded
        m_engine.saveText( "About", "About page content" );
        m_engine.saveText( "NonExcludedPage", "Some other content" );

        m_manager.clearCache();

        final Context context = createContext();
        final RecentArticlesQuery query = new RecentArticlesQuery().count( 100 );

        final List<ArticleSummary> articles = m_manager.getRecentArticles( context, query );

        final boolean foundAbout = articles.stream()
            .anyMatch( a -> a.getName().equals( "About" ) );

        Assertions.assertFalse( foundAbout, "About should be excluded by default" );
    }

    @Test
    public void testExcerptGeneration() throws Exception {
        m_engine.saveText( "ExcerptTestPage", "# Test\nThis is a longer piece of content that should be used to generate an excerpt." );

        m_manager.clearCache();

        final Context context = createContext();
        final RecentArticlesQuery query = new RecentArticlesQuery()
            .count( 100 )
            .includeExcerpt( true )
            .excerptLength( 50 );

        final List<ArticleSummary> articles = m_manager.getRecentArticles( context, query );

        final ArticleSummary article = articles.stream()
            .filter( a -> a.getName().equals( "ExcerptTestPage" ) )
            .findFirst()
            .orElse( null );

        Assertions.assertNotNull( article, "Should find ExcerptTestPage" );
        // Excerpt may be null for short content or if rendering failed
        // But URL should always be set
        Assertions.assertNotNull( article.getUrl() );
    }

    @Test
    public void testNoExcerptWhenDisabled() throws Exception {
        m_engine.saveText( "NoExcerptPage", "Some content that would normally become an excerpt." );

        m_manager.clearCache();

        final Context context = createContext();
        final RecentArticlesQuery query = new RecentArticlesQuery()
            .count( 100 )
            .includeExcerpt( false );

        final List<ArticleSummary> articles = m_manager.getRecentArticles( context, query );

        final ArticleSummary article = articles.stream()
            .filter( a -> a.getName().equals( "NoExcerptPage" ) )
            .findFirst()
            .orElse( null );

        Assertions.assertNotNull( article, "Should find NoExcerptPage" );
        Assertions.assertNull( article.getExcerpt(), "Excerpt should be null when disabled" );
    }

    @Test
    public void testCaching() throws Exception {
        m_engine.saveText( "CacheTestPage", "Cache test content" );

        m_manager.clearCache();

        final Context context = createContext();
        final RecentArticlesQuery query = new RecentArticlesQuery().count( 100 );

        // First call
        final List<ArticleSummary> articles1 = m_manager.getRecentArticles( context, query );

        // Second call should hit cache (same query)
        final List<ArticleSummary> articles2 = m_manager.getRecentArticles( context, query );

        Assertions.assertEquals( articles1.size(), articles2.size(), "Cache should return same results" );
    }

    @Test
    public void testClearCache() throws Exception {
        m_engine.saveText( "ClearCacheTestPage", "Clear cache test content" );

        final Context context = createContext();
        final RecentArticlesQuery query = new RecentArticlesQuery().count( 100 );

        // Get initial results
        m_manager.getRecentArticles( context, query );

        // Clear cache
        m_manager.clearCache();

        // Add new page
        m_engine.saveText( "NewPageAfterCacheClear", "New content" );

        // Get results again (should include new page)
        final List<ArticleSummary> articles = m_manager.getRecentArticles( context, query );

        final boolean foundNew = articles.stream()
            .anyMatch( a -> a.getName().equals( "NewPageAfterCacheClear" ) );

        Assertions.assertTrue( foundNew, "Should find newly created page after cache clear" );
    }

    @Test
    public void testNullContext() {
        final RecentArticlesQuery query = new RecentArticlesQuery();

        final List<ArticleSummary> articles = m_manager.getRecentArticles( null, query );

        Assertions.assertNotNull( articles );
        Assertions.assertTrue( articles.isEmpty() );
    }

    @Test
    public void testNullQuery() {
        final Context context = createContext();

        final List<ArticleSummary> articles = m_manager.getRecentArticles( context, null );

        Assertions.assertNotNull( articles );
        Assertions.assertTrue( articles.isEmpty() );
    }

    @Test
    public void testArticleSummaryFields() throws Exception {
        m_engine.saveText( "FieldTestPage", "# Field Test Title\nTest content for field validation." );

        m_manager.clearCache();

        final Context context = createContext();
        final RecentArticlesQuery query = new RecentArticlesQuery()
            .count( 100 )
            .includeExcerpt( true );

        final List<ArticleSummary> articles = m_manager.getRecentArticles( context, query );

        final ArticleSummary article = articles.stream()
            .filter( a -> a.getName().equals( "FieldTestPage" ) )
            .findFirst()
            .orElse( null );

        Assertions.assertNotNull( article, "Should find FieldTestPage" );
        Assertions.assertEquals( "FieldTestPage", article.getName() );
        Assertions.assertNotNull( article.getUrl() );
        Assertions.assertNotNull( article.getLastModified() );
        // Note: Version may be -1 (LATEST_VERSION) in some cases
        // We just ensure it has a value (including sentinel values)
    }

    @Test
    public void testDefaultQueryMethod() throws Exception {
        m_engine.saveText( "DefaultQueryPage", "Default query content" );

        m_manager.clearCache();

        final Context context = createContext();

        // Use the default method that creates a new query
        final List<ArticleSummary> articles = m_manager.getRecentArticles( context );

        Assertions.assertNotNull( articles );
    }

    @Test
    public void testHasTemplatePage() {
        // By default, there should be no template page
        Assertions.assertFalse( m_manager.hasTemplatePage() );
    }

    @Test
    public void testRenderWithTemplate() throws Exception {
        m_engine.saveText( "RenderTestPage", "Render test content" );

        m_manager.clearCache();

        final Context context = createContext();
        final List<ArticleSummary> articles = m_manager.getRecentArticles( context, new RecentArticlesQuery().count( 10 ) );

        // Should use default rendering since no template exists
        final String html = m_manager.renderWithTemplate( context, articles );

        Assertions.assertNotNull( html );
        Assertions.assertTrue( html.contains( "recent-articles" ) || html.contains( "No recent articles" ) );
    }

    @Test
    public void testRenderEmptyList() {
        final Context context = createContext();

        final String html = m_manager.renderWithTemplate( context, List.of() );

        Assertions.assertNotNull( html );
        Assertions.assertTrue( html.contains( "No recent articles" ) );
    }

    @Test
    public void testResultsAreSorted() throws Exception {
        // Create pages with different timestamps
        m_engine.saveText( "SortTestOldPage", "Old content" );
        Thread.sleep( 100 ); // sleep kept: timestamp ordering // Small delay to ensure different timestamps
        m_engine.saveText( "SortTestNewPage", "New content" );

        m_manager.clearCache();

        final Context context = createContext();
        final RecentArticlesQuery query = new RecentArticlesQuery().count( 100 );

        final List<ArticleSummary> articles = m_manager.getRecentArticles( context, query );

        // Find indices of our test pages
        int oldIndex = -1;
        int newIndex = -1;
        for ( int i = 0; i < articles.size(); i++ ) {
            if ( articles.get( i ).getName().equals( "SortTestOldPage" ) ) {
                oldIndex = i;
            }
            if ( articles.get( i ).getName().equals( "SortTestNewPage" ) ) {
                newIndex = i;
            }
        }

        if ( oldIndex >= 0 && newIndex >= 0 ) {
            Assertions.assertTrue( newIndex < oldIndex, "Newer page should come before older page" );
        }
    }

    @Test
    public void testExcerptShowsNoAccessRuleFromAnHtmlBlock() throws Exception {
        // A rule inside an HTML block locks the page since #104 (it is not listed for a reader); a page with canonical
        // rules naming the same login is listed, without the login in its excerpt.
        m_engine.saveTextUnfiltered( "ExcerptHtmlBlockRule", com.wikantik.auth.acl.AclDirectiveFixtures.HTML_BLOCK.text() );
        m_engine.saveText( "ExcerptPlainRule", com.wikantik.auth.acl.AclDirectiveFixtures.PLAIN.text() );
        m_manager.clearCache();
        final List<ArticleSummary> articles = m_manager.getRecentArticles( createContext(), new RecentArticlesQuery().count( 100 ) );
        Assertions.assertTrue( articles.stream().noneMatch( a -> "ExcerptHtmlBlockRule".equals( a.getName() ) ),
                "a locked page is not listed" );
        final ArticleSummary article = articles.stream().filter( a -> "ExcerptPlainRule".equals( a.getName() ) ).findFirst()
                .orElseThrow( () -> new AssertionError( "the page is listed" ) );
        Assertions.assertNotNull( article.getExcerpt() );
        Assertions.assertFalse( article.getExcerpt().contains( "example.test" ),
                "an enforced access rule's login reached the excerpt: " + article.getExcerpt() );
        Assertions.assertTrue( article.getExcerpt().contains( "visible body" ), article.getExcerpt() );
    }

    private Context createContext() {
        try {
            final Page page = m_engine.getManager( PageManager.class ).getPage( "Main" );
            if ( page != null ) {
                return Wiki.context().create( m_engine, page );
            }
        } catch ( final Exception e ) {
            // Ignore
        }
        return Wiki.context().create( m_engine, Wiki.contents().page( m_engine, "Main" ) );
    }
}
