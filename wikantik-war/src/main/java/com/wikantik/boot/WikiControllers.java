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

import com.wikantik.api.core.Engine;
import com.wikantik.attachment.AttachmentServlet;
import com.wikantik.content.AtomFeedServlet;
import com.wikantik.content.RecentArticlesServlet;
import com.wikantik.http.analytics.AnalyticsProxyServlet;
import com.wikantik.observability.HaDrainServlet;
import com.wikantik.observability.HealthServlet;
import com.wikantik.observability.MetricsServlet;
import com.wikantik.rest.AdminAgentGradeAuditServlet;
import com.wikantik.rest.AdminAgentReportsResource;
import com.wikantik.rest.AdminApiKeysResource;
import com.wikantik.rest.AdminAttestationsResource;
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
import com.wikantik.rest.PinsResource;
import com.wikantik.rest.AttestationsResource;
import com.wikantik.rest.RecentChangesResource;
import com.wikantik.rest.SearchResource;
import com.wikantik.rest.SelfApiKeysResource;
import com.wikantik.rest.StructuralIndexHealthResource;
import com.wikantik.rest.StructureResource;
import com.wikantik.scim.ScimDiscoveryResource;
import com.wikantik.scim.ScimGroupResource;
import com.wikantik.scim.ScimUserResource;
import com.wikantik.ui.SitemapServlet;
import jakarta.servlet.ServletContext;
import org.springframework.beans.factory.BeanRegistrar;
import org.springframework.beans.factory.BeanRegistry;
import org.springframework.core.env.Environment;

import java.util.function.Function;

/**
 * Every controller, that is every endpoint except those the MCP and tool servers' own listeners add and those of
 * {@link WikiServlets}. A controller names its URLs itself; {@link SpringMvcConfig} makes the container send them here.
 *
 * <p>Each is created at its first request unless {@link SpringMvcConfig} asks earlier, so starting the container alone
 * starts no wiki. {@code ContainerSurfaceTest} compares the result with {@code src/main/surface/container-surface.json};
 * an intended change edits both.</p>
 */
final class WikiControllers implements BeanRegistrar {

    @Override
    public void register( final BeanRegistry registry, final Environment environment ) {
        readers( registry );
        api( registry );
        administration( registry );
        scim( registry );
        observability( registry );
    }

    private static void readers( final BeanRegistry registry ) {
        add( registry, AttachmentServlet.class, AttachmentServlet::new );
        add( registry, SitemapServlet.class, SitemapServlet::new );
        add( registry, AtomFeedServlet.class, AtomFeedServlet::new );
        add( registry, AnalyticsProxyServlet.class, AnalyticsProxyServlet::new );
        add( registry, OntologySparqlResource.class, OntologySparqlResource::new );
        add( registry, OntologyResourceResource.class, OntologyResourceResource::new );
        add( registry, OntologyExportResource.class, OntologyExportResource::new );
    }

    private static void api( final BeanRegistry registry ) {
        add( registry, RecentArticlesServlet.class, RecentArticlesServlet::new );
        add( registry, PageResource.class, PageResource::new );
        add( registry, PageListResource.class, PageListResource::new );
        add( registry, AuthResource.class, AuthResource::new );
        add( registry, SearchResource.class, SearchResource::new );
        add( registry, HistoryResource.class, HistoryResource::new );
        add( registry, BacklinksResource.class, BacklinksResource::new );
        add( registry, StructureResource.class, StructureResource::new );
        add( registry, PageByIdResource.class, PageByIdResource::new );
        add( registry, FrontmatterSchemaResource.class, FrontmatterSchemaResource::new );
        add( registry, PageTemplatesResource.class, PageTemplatesResource::new );
        add( registry, MentionScanResource.class, MentionScanResource::new );
        add( registry, FrontmatterValidateResource.class, FrontmatterValidateResource::new );
        add( registry, PageForAgentResource.class, PageForAgentResource::new );
        add( registry, BundleResource.class, BundleResource::new );
        add( registry, ExportResource.class, ExportResource::new );
        add( registry, BriefingResource.class, BriefingResource::new );
        add( registry, PinsResource.class, PinsResource::new );
        add( registry, AttestationsResource.class, AttestationsResource::new );
        add( registry, PageGraphSnapshotResource.class, PageGraphSnapshotResource::new );
        add( registry, AttachmentResource.class, AttachmentResource::new );
        add( registry, DerivedIngestResource.class, DerivedIngestResource::new );
        add( registry, ObsidianImportResource.class, ObsidianImportResource::new );
        add( registry, DiffResource.class, DiffResource::new );
        add( registry, RecentChangesResource.class, RecentChangesResource::new );
        add( registry, ChangesResource.class, ChangesResource::new );
        add( registry, CapabilitiesResource.class, CapabilitiesResource::new );
        add( registry, FeaturedResource.class, FeaturedResource::new );
        add( registry, CollabResource.class, CollabResource::new );
        add( registry, OutboundLinksResource.class, OutboundLinksResource::new );
        add( registry, CommentThreadResource.class, CommentThreadResource::new );
        add( registry, ConvertResource.class, ConvertResource::new );
        add( registry, FenceRenderResource.class, FenceRenderResource::new );
        add( registry, MentionableUsersResource.class, MentionableUsersResource::new );
        add( registry, MyMentionsResource.class, MyMentionsResource::new );
        add( registry, MyPagesResource.class, MyPagesResource::new );
        add( registry, SelfApiKeysResource.class, SelfApiKeysResource::new );
    }

    /** Administration, behind AdminAuthFilter. */
    private static void administration( final BeanRegistry registry ) {
        add( registry, AdminStructuralConflictsResource.class, AdminStructuralConflictsResource::new );
        add( registry, AdminVerificationResource.class, AdminVerificationResource::new );
        add( registry, AdminFrontmatterIssuesResource.class, AdminFrontmatterIssuesResource::new );
        add( registry, AdminAgentGradeAuditServlet.class, AdminAgentGradeAuditServlet::new );
        add( registry, AdminProfilingServlet.class, AdminProfilingServlet::new );
        add( registry, AdminRetrievalQualityResource.class, AdminRetrievalQualityResource::new );
        add( registry, AdminEmbeddingActivityResource.class, AdminEmbeddingActivityResource::new );
        add( registry, AdminOverviewResource.class, AdminOverviewResource::new );
        add( registry, AdminPageOwnershipResource.class, AdminPageOwnershipResource::new );
        add( registry, AdminUserResource.class, AdminUserResource::new );
        add( registry, AdminContentResource.class, AdminContentResource::new );
        add( registry, AdminOntologyResource.class, AdminOntologyResource::new );
        add( registry, AdminContentDatesResource.class, AdminContentDatesResource::new );
        add( registry, AdminDerivedResource.class, AdminDerivedResource::new );
        add( registry, AdminClusterResource.class, AdminClusterResource::new );
        add( registry, ConnectorAdminResource.class, ConnectorAdminResource::new );
        add( registry, ConnectorCredentialsResource.class, ConnectorCredentialsResource::new );
        add( registry, GoogleDriveAuthResource.class, GoogleDriveAuthResource::new );
        add( registry, AdminDriftResource.class, AdminDriftResource::new );
        add( registry, InsightsIngestResource.class, InsightsIngestResource::new );
        add( registry, InsightsResource.class, InsightsResource::new );
        add( registry, InsightsBacklogResource.class, InsightsBacklogResource::new );
        add( registry, InsightsReadersResource.class, InsightsReadersResource::new );
        add( registry, AdminGroupResource.class, AdminGroupResource::new );
        add( registry, AdminPolicyResource.class, AdminPolicyResource::new );
        add( registry, AdminEmbeddingsResource.class, AdminEmbeddingsResource::new );
        add( registry, AdminApiKeysResource.class, AdminApiKeysResource::new );
        add( registry, AdminAuditResource.class, AdminAuditResource::new );
        add( registry, AdminAttestationsResource.class, AdminAttestationsResource::new );
        add( registry, AdminCollabResource.class, AdminCollabResource::new );
        // On HaRoleFilter's pass list.
        add( registry, AdminHaResource.class, AdminHaResource::new );
        add( registry, AdminAgentReportsResource.class, AdminAgentReportsResource::new );
        add( registry, AdminFeaturedResource.class, AdminFeaturedResource::new );
    }

    /** SCIM 2.0, behind ScimAccessFilter. */
    private static void scim( final BeanRegistry registry ) {
        add( registry, ScimUserResource.class, ScimUserResource::new );
        add( registry, ScimGroupResource.class, ScimGroupResource::new );
        registry.registerBean( ScimDiscoveryResource.class, spec -> spec.lazyInit().supplier( beans -> new ScimDiscoveryResource() ) );
    }

    private static void observability( final BeanRegistry registry ) {
        add( registry, StructuralIndexHealthResource.class, StructuralIndexHealthResource::new );
        registry.registerBean( HealthServlet.class, spec -> spec.lazyInit()
                .supplier( beans -> new HealthServlet( beans.bean( ServletContext.class ) ) ) );
        registry.registerBean( MetricsServlet.class, spec -> spec.lazyInit()
                .supplier( beans -> new MetricsServlet( beans.bean( ServletContext.class ) ) ) );
        // DrainOnStop asks here that the container hand its lease over.
        registry.registerBean( HaDrainServlet.class, spec -> spec.lazyInit().supplier( beans -> new HaDrainServlet() ) );
    }

    private static < T > void add( final BeanRegistry registry, final Class< T > type, final Function< Engine, T > constructor ) {
        registry.registerBean( type, spec -> spec.lazyInit()
                .supplier( beans -> constructor.apply( beans.bean( Engine.class ) ) ) );
    }
}
