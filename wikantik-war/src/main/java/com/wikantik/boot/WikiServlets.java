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
package com.wikantik.boot;

import com.wikantik.attachment.AttachmentServlet;
import com.wikantik.auth.sso.SSOCallbackServlet;
import com.wikantik.auth.sso.SSORedirectServlet;
import com.wikantik.auth.sso.SsoBackChannelLogoutServlet;
import com.wikantik.content.AtomFeedServlet;
import com.wikantik.content.RecentArticlesServlet;
import com.wikantik.http.analytics.AnalyticsProxyServlet;
import com.wikantik.observability.HaDrainServlet;
import com.wikantik.observability.HealthServlet;
import com.wikantik.observability.MetricsServlet;
import com.wikantik.rest.AdminAgentGradeAuditServlet;
import com.wikantik.rest.AdminAgentReportsResource;
import com.wikantik.rest.AdminApiKeysResource;
import com.wikantik.rest.AdminAuditResource;
import com.wikantik.rest.AdminClusterResource;
import com.wikantik.rest.AdminCollabResource;
import com.wikantik.rest.AdminContentDatesResource;
import com.wikantik.rest.AdminContentResource;
import com.wikantik.rest.AdminDerivedResource;
import com.wikantik.rest.AdminDriftResource;
import com.wikantik.rest.AdminEmbeddingActivityResource;
import com.wikantik.rest.AdminEmbeddingsResource;
import com.wikantik.rest.AdminFeaturedResource;
import com.wikantik.rest.AdminFrontmatterIssuesResource;
import com.wikantik.rest.AdminGroupResource;
import com.wikantik.rest.AdminHaResource;
import com.wikantik.rest.AdminOntologyResource;
import com.wikantik.rest.AdminOverviewResource;
import com.wikantik.rest.AdminPageOwnershipResource;
import com.wikantik.rest.AdminPolicyResource;
import com.wikantik.rest.AdminProfilingServlet;
import com.wikantik.rest.AdminRetrievalQualityResource;
import com.wikantik.rest.AdminStructuralConflictsResource;
import com.wikantik.rest.AdminUserResource;
import com.wikantik.rest.AdminVerificationResource;
import com.wikantik.rest.AttachmentResource;
import com.wikantik.rest.AuthResource;
import com.wikantik.rest.BacklinksResource;
import com.wikantik.rest.BriefingResource;
import com.wikantik.rest.BundleResource;
import com.wikantik.rest.CapabilitiesResource;
import com.wikantik.rest.ChangesResource;
import com.wikantik.rest.CollabResource;
import com.wikantik.rest.CommentThreadResource;
import com.wikantik.rest.ConnectorAdminResource;
import com.wikantik.rest.ConnectorCredentialsResource;
import com.wikantik.rest.ConvertResource;
import com.wikantik.rest.DerivedIngestResource;
import com.wikantik.rest.DiffResource;
import com.wikantik.rest.ExportResource;
import com.wikantik.rest.FeaturedResource;
import com.wikantik.rest.FenceRenderResource;
import com.wikantik.rest.FrontmatterSchemaResource;
import com.wikantik.rest.FrontmatterValidateResource;
import com.wikantik.rest.GoogleDriveAuthResource;
import com.wikantik.rest.HistoryResource;
import com.wikantik.rest.InsightsBacklogResource;
import com.wikantik.rest.InsightsIngestResource;
import com.wikantik.rest.InsightsReadersResource;
import com.wikantik.rest.InsightsResource;
import com.wikantik.rest.JsonErrorServlet;
import com.wikantik.rest.MentionScanResource;
import com.wikantik.rest.MentionableUsersResource;
import com.wikantik.rest.MyMentionsResource;
import com.wikantik.rest.MyPagesResource;
import com.wikantik.rest.ObsidianImportResource;
import com.wikantik.rest.OntologyExportResource;
import com.wikantik.rest.OntologyResourceResource;
import com.wikantik.rest.OntologySparqlResource;
import com.wikantik.rest.OutboundLinksResource;
import com.wikantik.rest.PageByIdResource;
import com.wikantik.rest.PageForAgentResource;
import com.wikantik.rest.PageGraphSnapshotResource;
import com.wikantik.rest.PageListResource;
import com.wikantik.rest.PageResource;
import com.wikantik.rest.PageTemplatesResource;
import com.wikantik.rest.RecentChangesResource;
import com.wikantik.rest.SearchResource;
import com.wikantik.rest.SelfApiKeysResource;
import com.wikantik.rest.StructuralIndexHealthResource;
import com.wikantik.rest.StructureResource;
import com.wikantik.scim.ScimDiscoveryResource;
import com.wikantik.scim.ScimGroupResource;
import com.wikantik.scim.ScimUserResource;
import com.wikantik.ui.SitemapServlet;
import jakarta.servlet.MultipartConfigElement;
import jakarta.servlet.Servlet;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletRegistration;

import java.util.Set;

/**
 * Every servlet and the URLs it answers, except those the MCP and tool servers' own listeners add.
 *
 * <p>{@code ContainerSurfaceTest} compares the result with {@code src/main/surface/container-surface.json}; an intended
 * change edits both.</p>
 */
final class WikiServlets {

    private WikiServlets() {
    }

    static void register( final ServletContext context ) {
        readers( context );
        api( context );
        administration( context );
        scim( context );
        singleSignOn( context );
        observability( context );
    }

    private static void readers( final ServletContext context ) {
        add( context, "AttachmentServlet", AttachmentServlet.class, "/attach/*" );
        add( context, "SitemapServlet", SitemapServlet.class, "/sitemap.xml" );
        add( context, "AtomFeedServlet", AtomFeedServlet.class, "/feed.xml" );
        add( context, "AnalyticsProxyServlet", AnalyticsProxyServlet.class, "/analytics/*" );
        add( context, "OntologySparqlResource", OntologySparqlResource.class, "/sparql" );
        add( context, "OntologyResourceResource", OntologyResourceResource.class, "/id/*" );
        add( context, "OntologyExportResource", OntologyExportResource.class, "/export/*" );
    }

    private static void api( final ServletContext context ) {
        add( context, "RecentArticlesServlet", RecentArticlesServlet.class, "/api/recent-articles" );
        add( context, "PageResource", PageResource.class, "/api/pages/*" );
        add( context, "PageListResource", PageListResource.class, "/api/pages" );
        add( context, "AuthResource", AuthResource.class, "/api/auth/*" );
        add( context, "SearchResource", SearchResource.class, "/api/search" );
        add( context, "HistoryResource", HistoryResource.class, "/api/history/*" );
        add( context, "BacklinksResource", BacklinksResource.class, "/api/backlinks/*" );
        add( context, "StructureResource", StructureResource.class, "/api/structure/*" );
        add( context, "PageByIdResource", PageByIdResource.class, "/api/pages/by-id/*" );
        add( context, "FrontmatterSchemaResource", FrontmatterSchemaResource.class, "/api/frontmatter-schema" );
        add( context, "PageTemplatesResource", PageTemplatesResource.class, "/api/page-templates" );
        add( context, "MentionScanResource", MentionScanResource.class, "/api/mentions/scan" );
        add( context, "FrontmatterValidateResource", FrontmatterValidateResource.class, "/api/frontmatter/validate" );
        add( context, "PageForAgentResource", PageForAgentResource.class, "/api/pages/for-agent/*" );
        add( context, "BundleResource", BundleResource.class, "/api/bundle" );
        add( context, "ExportResource", ExportResource.class, "/api/export", "/api/export/*" );
        add( context, "BriefingResource", BriefingResource.class, "/api/briefing" );
        add( context, "PageGraphSnapshotResource", PageGraphSnapshotResource.class, "/api/page-graph/snapshot" );
        add( context, "AttachmentResource", AttachmentResource.class,
                "/api/attachments/*" ).setMultipartConfig( upTo( 50 ) );
        add( context, "DerivedIngestResource", DerivedIngestResource.class,
                "/api/ingest" ).setMultipartConfig( upTo( 50 ) );
        // Created at startup, once the engine exists: init() clears stale upload folders.
        final ServletRegistration.Dynamic obsidian =
                add( context, "ObsidianImportResource", ObsidianImportResource.class, "/api/import/obsidian/*" );
        obsidian.setLoadOnStartup( 1 );
        obsidian.setMultipartConfig( upTo( 200 ) );
        add( context, "DiffResource", DiffResource.class, "/api/diff/*" );
        add( context, "RecentChangesResource", RecentChangesResource.class, "/api/recent-changes" );
        add( context, "ChangesResource", ChangesResource.class, "/api/changes" );
        add( context, "CapabilitiesResource", CapabilitiesResource.class, "/api/capabilities" );
        add( context, "FeaturedResource", FeaturedResource.class, "/api/featured" );
        // GET /updates is a long poll, so this servlet and every filter in front of it are asynchronous
        // (ApiFilterChainAsyncTest).
        add( context, "CollabResource", CollabResource.class, "/api/collab/*" ).setAsyncSupported( true );
        add( context, "OutboundLinksResource", OutboundLinksResource.class, "/api/outbound-links/*" );
        add( context, "CommentThreadResource", CommentThreadResource.class, "/api/comment-threads/*" );
        add( context, "ConvertResource", ConvertResource.class, "/api/convert/*" );
        add( context, "FenceRenderResource", FenceRenderResource.class, "/api/fences/*" );
        add( context, "MentionableUsersResource", MentionableUsersResource.class, "/api/users/mentionable/*" );
        add( context, "MyMentionsResource", MyMentionsResource.class, "/api/me/mentions/*" );
        add( context, "MyPagesResource", MyPagesResource.class, "/api/me/pages/*" );
        add( context, "SelfApiKeysResource", SelfApiKeysResource.class, "/api/self/apikeys/*", "/api/self/apikeys" );
    }

    /** Administration, behind AdminAuthFilter. */
    private static void administration( final ServletContext context ) {
        add( context, "AdminStructuralConflictsResource", AdminStructuralConflictsResource.class,
                "/admin/page-graph/conflicts" );
        add( context, "AdminVerificationResource", AdminVerificationResource.class, "/admin/verification" );
        add( context, "AdminFrontmatterIssuesResource", AdminFrontmatterIssuesResource.class,
                "/admin/frontmatter-issues" );
        add( context, "AdminAgentGradeAuditServlet", AdminAgentGradeAuditServlet.class, "/admin/agent-grade-audit" );
        add( context, "AdminProfilingServlet", AdminProfilingServlet.class, "/admin/profiling/jfr/*" );
        add( context, "AdminRetrievalQualityResource", AdminRetrievalQualityResource.class,
                "/admin/retrieval-quality", "/admin/retrieval-quality/*" );
        add( context, "AdminEmbeddingActivityResource", AdminEmbeddingActivityResource.class,
                "/admin/embedding-activity" );
        add( context, "AdminOverviewResource", AdminOverviewResource.class, "/admin/overview" );
        add( context, "AdminPageOwnershipResource", AdminPageOwnershipResource.class, "/admin/page-ownership/*" );
        add( context, "AdminUserResource", AdminUserResource.class, "/admin/users/*", "/admin/users" );
        add( context, "AdminContentResource", AdminContentResource.class, "/admin/content/*" );
        add( context, "AdminOntologyResource", AdminOntologyResource.class, "/admin/ontology/*" );
        add( context, "AdminContentDatesResource", AdminContentDatesResource.class, "/admin/seo/content-dates/*" );
        add( context, "AdminDerivedResource", AdminDerivedResource.class, "/admin/derived/*" );
        add( context, "AdminClusterResource", AdminClusterResource.class, "/admin/clusters/*" );
        add( context, "ConnectorAdminResource", ConnectorAdminResource.class, "/admin/connectors/*" );
        add( context, "ConnectorCredentialsResource", ConnectorCredentialsResource.class,
                "/admin/connector-credentials/*" );
        add( context, "GoogleDriveAuthResource", GoogleDriveAuthResource.class, "/admin/connector-oauth/gdrive/*" );
        add( context, "AdminDriftResource", AdminDriftResource.class, "/admin/drift/*" );
        add( context, "InsightsIngestResource", InsightsIngestResource.class, "/admin/insights/ingest" );
        add( context, "InsightsResource", InsightsResource.class, "/admin/insights/acquisition" );
        add( context, "InsightsBacklogResource", InsightsBacklogResource.class, "/admin/insights/backlog" );
        add( context, "InsightsReadersResource", InsightsReadersResource.class, "/admin/insights/readers" );
        add( context, "AdminGroupResource", AdminGroupResource.class, "/admin/groups/*", "/admin/groups" );
        add( context, "AdminPolicyResource", AdminPolicyResource.class, "/admin/policy/*", "/admin/policy" );
        add( context, "AdminEmbeddingsResource", AdminEmbeddingsResource.class, "/admin/embeddings/*" );
        add( context, "AdminApiKeysResource", AdminApiKeysResource.class, "/admin/apikeys/*", "/admin/apikeys" );
        add( context, "AdminAuditResource", AdminAuditResource.class, "/admin/audit", "/admin/audit/*" );
        add( context, "AdminCollabResource", AdminCollabResource.class, "/admin/collab/*" );
        // On HaRoleFilter's pass list.
        add( context, "AdminHaResource", AdminHaResource.class, "/admin/ha", "/admin/ha/*" );
        add( context, "AdminAgentReportsResource", AdminAgentReportsResource.class, "/admin/agent-reports" );
        add( context, "AdminFeaturedResource", AdminFeaturedResource.class, "/admin/featured" );
    }

    /** SCIM 2.0, behind ScimAccessFilter. */
    private static void scim( final ServletContext context ) {
        add( context, "ScimUserResource", ScimUserResource.class, "/scim/v2/Users", "/scim/v2/Users/*" );
        add( context, "ScimGroupResource", ScimGroupResource.class, "/scim/v2/Groups", "/scim/v2/Groups/*" );
        add( context, "ScimDiscoveryResource", ScimDiscoveryResource.class,
                "/scim/v2/ServiceProviderConfig", "/scim/v2/Schemas", "/scim/v2/ResourceTypes" );
    }

    private static void singleSignOn( final ServletContext context ) {
        add( context, "SSORedirectServlet", SSORedirectServlet.class, "/sso/login" );
        add( context, "SSOCallbackServlet", SSOCallbackServlet.class, "/sso/callback" );
        add( context, "SsoBackChannelLogoutServlet", SsoBackChannelLogoutServlet.class, "/sso/backchannel" );
    }

    private static void observability( final ServletContext context ) {
        add( context, "StructuralIndexHealthResource", StructuralIndexHealthResource.class,
                "/api/health/structural-index" );
        add( context, "HealthServlet", HealthServlet.class, "/api/health", "/api/health/ready" );
        add( context, "MetricsServlet", MetricsServlet.class, "/metrics" );
        // DrainOnStop asks here that the container hand its lease over.
        add( context, "HaDrainServlet", HaDrainServlet.class, "/api/health/drain" );
        // Error pages as JSON, for clients that must never see the container's HTML.
        add( context, "JsonErrorServlet", JsonErrorServlet.class, "/api-error" );
    }

    /** Created at the first request, and synchronous, unless the caller says otherwise. */
    private static ServletRegistration.Dynamic add( final ServletContext context, final String name,
                                                    final Class< ? extends Servlet > type, final String... patterns ) {
        final ServletRegistration.Dynamic servlet = context.addServlet( name, type );
        if ( servlet == null ) {
            throw new IllegalStateException( "Servlet registered twice: " + name );
        }
        final Set< String > taken = servlet.addMapping( patterns );
        if ( !taken.isEmpty() ) {
            throw new IllegalStateException( name + " cannot answer " + taken + ": another servlet already does" );
        }
        return servlet;
    }

    /** Uploads up to {@code megabytes}, for one file and for the whole request; always spooled to disk. */
    private static MultipartConfigElement upTo( final long megabytes ) {
        final long bytes = megabytes * 1024 * 1024;
        return new MultipartConfigElement( "", bytes, bytes, 0 );
    }
}
