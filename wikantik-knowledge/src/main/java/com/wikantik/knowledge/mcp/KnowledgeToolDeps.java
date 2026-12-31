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
package com.wikantik.knowledge.mcp;

import com.wikantik.attestation.ApprovalViews;
import com.wikantik.knowledge.currency.PageCurrency;
import com.wikantik.agentreports.AgentReportService;
import com.wikantik.api.agent.ForAgentProjectionService;
import com.wikantik.api.briefing.BriefingAssemblyService;
import com.wikantik.api.briefing.BriefingLogService;
import com.wikantik.api.bundle.BundleAssemblyService;
import com.wikantik.api.identity.PublicIdentity;
import com.wikantik.api.knowledge.ContextRetrievalService;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.managers.ReferenceManager;
import com.wikantik.api.pagegraph.StructuralIndexService;
import com.wikantik.api.querylog.QueryLogService;
import com.wikantik.citation.CitationRepository;
import com.wikantik.ontology.OntologyModelManager;

import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Collaborator bundle for {@link KnowledgeMcpInitializer#assembleTools(KnowledgeToolDeps)}.
 * Every collaborator is optional (null = that tool group is not wired); the two log
 * services and the reference manager are {@link Supplier}s because they are set during engine
 * startup (the reference manager by an asynchronous page scan) and must be resolved at call time
 * to avoid startup-ordering coupling.
 *
 * <p>Built via {@link #builder()} so wiring sites name each dependency explicitly
 * instead of threading a long positional parameter list.</p>
 */
final class KnowledgeToolDeps {

    private final ContextRetrievalService ctxService;
    private final PageManager pageManager;
    private final StructuralIndexService structuralIndex;
    private final ForAgentProjectionService forAgent;
    private final Approvals approvals;
    private final BundleAssemblyService bundleService;
    private final BriefingAssemblyService briefingService;
    private final OntologyModelManager ontoMgr;
    private final CitationRepository citationRepo;
    private final Supplier< QueryLogService > queryLog;
    private final Supplier< BriefingLogService > briefingLog;
    private final PageViewGate viewGate;
    private final Supplier< com.wikantik.api.core.Context > searchContext;
    private final Supplier< PublicIdentity > publicIdentity;
    private final Supplier< ReferenceManager > referenceManager;
    private final Predicate< String > draftActive;
    private final Supplier< com.wikantik.api.livevalues.LiveValues > liveValues;
    private final Supplier< AgentReportService > agentReports;
    private final double strongSimilarity;
    private final double partialSimilarity;
    private final boolean clusterPrefilter;
    private final PageCurrency currency;
    private final Supplier< com.wikantik.attestation.AttestationStore > attestations;

    private KnowledgeToolDeps( final Builder b ) {
        this.ctxService = b.ctxService;
        this.pageManager = b.pageManager;
        this.structuralIndex = b.structuralIndex;
        this.forAgent = b.forAgent;
        this.approvals = new Approvals( b.approvalViews, b.approvalPeople );
        this.bundleService = b.bundleService;
        this.briefingService = b.briefingService;
        this.ontoMgr = b.ontoMgr;
        this.citationRepo = b.citationRepo;
        this.queryLog = java.util.Objects.requireNonNullElse( b.queryLog, () -> null );
        this.briefingLog = java.util.Objects.requireNonNullElse( b.briefingLog, () -> null );
        this.viewGate = java.util.Objects.requireNonNullElse( b.viewGate, PageViewGate.ALLOW_ALL );
        this.searchContext = java.util.Objects.requireNonNullElse( b.searchContext, () -> null );
        this.publicIdentity = java.util.Objects.requireNonNullElse( b.publicIdentity, () -> null );
        this.referenceManager = java.util.Objects.requireNonNullElse( b.referenceManager, () -> null );
        this.draftActive = java.util.Objects.requireNonNullElse( b.draftActive, p -> false );
        this.liveValues = java.util.Objects.requireNonNullElse( b.liveValues, () -> null );
        this.agentReports = java.util.Objects.requireNonNullElse( b.agentReports, () -> null );
        this.strongSimilarity = b.strongSimilarity;
        this.partialSimilarity = b.partialSimilarity;
        this.clusterPrefilter = b.clusterPrefilter;
        this.currency = java.util.Objects.requireNonNullElse( b.currency, PageCurrency.NONE );
        this.attestations = java.util.Objects.requireNonNullElse( b.attestations, () -> null );
    }

    static Builder builder() {
        return new Builder();
    }

    ContextRetrievalService ctxService() { return ctxService; }
    PageManager pageManager() { return pageManager; }
    StructuralIndexService structuralIndex() { return structuralIndex; }
    ForAgentProjectionService forAgent() { return forAgent; }
    Approvals approvals() { return approvals; }
    BundleAssemblyService bundleService() { return bundleService; }
    BriefingAssemblyService briefingService() { return briefingService; }
    OntologyModelManager ontoMgr() { return ontoMgr; }
    CitationRepository citationRepo() { return citationRepo; }
    Supplier< QueryLogService > queryLog() { return queryLog; }
    Supplier< BriefingLogService > briefingLog() { return briefingLog; }
    PageViewGate viewGate() { return viewGate; }
    /** The context keyword search runs under; a null context means a guest. Goes with {@link #viewGate()}. */
    Supplier< com.wikantik.api.core.Context > searchContext() { return searchContext; }
    Supplier< PublicIdentity > publicIdentity() { return publicIdentity; }
    Supplier< ReferenceManager > referenceManager() { return referenceManager; }
    Predicate< String > draftActive() { return draftActive; }
    Supplier< com.wikantik.api.livevalues.LiveValues > liveValues() { return liveValues; }
    Supplier< AgentReportService > agentReports() { return agentReports; }
    double strongSimilarity() { return strongSimilarity; }
    double partialSimilarity() { return partialSimilarity; }
    boolean clusterPrefilter() { return clusterPrefilter; }
    PageCurrency currency() { return currency; }
    /** Supplies null while the attestation feature is off. */
    Supplier< com.wikantik.attestation.AttestationStore > attestations() { return attestations; }

    static final class Builder {
        private ContextRetrievalService ctxService;
        private PageManager pageManager;
        private StructuralIndexService structuralIndex;
        private ForAgentProjectionService forAgent;
        private Supplier< ApprovalViews > approvalViews = () -> null;
        private boolean approvalPeople;
        private BundleAssemblyService bundleService;
        private BriefingAssemblyService briefingService;
        private OntologyModelManager ontoMgr;
        private CitationRepository citationRepo;
        private Supplier< QueryLogService > queryLog;
        private Supplier< BriefingLogService > briefingLog;
        private PageViewGate viewGate;
        private Supplier< com.wikantik.api.core.Context > searchContext;
        private Supplier< PublicIdentity > publicIdentity;
        private Supplier< ReferenceManager > referenceManager;
        private Predicate< String > draftActive;
        private Supplier< com.wikantik.api.livevalues.LiveValues > liveValues;
        private Supplier< AgentReportService > agentReports;
        private double strongSimilarity = com.wikantik.api.bundle.BundleCoverage.DEFAULT_STRONG_SIMILARITY;
        private double partialSimilarity = com.wikantik.api.bundle.BundleCoverage.DEFAULT_PARTIAL_SIMILARITY;
        private boolean clusterPrefilter;
        private PageCurrency currency;
        private Supplier< com.wikantik.attestation.AttestationStore > attestations;

        Builder attestations( final Supplier< com.wikantik.attestation.AttestationStore > v ) { this.attestations = v; return this; }
        Builder clusterPrefilter( final boolean v ) { this.clusterPrefilter = v; return this; }

        Builder coverageThresholds( final double strong, final double partial ) {
            this.strongSimilarity = strong;
            this.partialSimilarity = partial;
            return this;
        }
        Builder currency( final PageCurrency v ) { this.currency = v; return this; }
        Builder agentReports( final Supplier< AgentReportService > v ) { this.agentReports = v; return this; }
        Builder ctxService( final ContextRetrievalService v ) { this.ctxService = v; return this; }
        Builder pageManager( final PageManager v ) { this.pageManager = v; return this; }
        Builder structuralIndex( final StructuralIndexService v ) { this.structuralIndex = v; return this; }
        Builder forAgent( final ForAgentProjectionService v ) { this.forAgent = v; return this; }
        /** The approval reads, giving null while the feature is off. */
        Builder approvalViews( final Supplier< ApprovalViews > v ) { this.approvalViews = v; return this; }
        /** Whether this set's answers name who approved and in which work item. */
        Builder approvalPeople( final boolean v ) { this.approvalPeople = v; return this; }
        Builder bundleService( final BundleAssemblyService v ) { this.bundleService = v; return this; }
        Builder briefingService( final BriefingAssemblyService v ) { this.briefingService = v; return this; }
        Builder ontoMgr( final OntologyModelManager v ) { this.ontoMgr = v; return this; }
        Builder citationRepo( final CitationRepository v ) { this.citationRepo = v; return this; }
        Builder queryLog( final Supplier< QueryLogService > v ) { this.queryLog = v; return this; }
        Builder briefingLog( final Supplier< BriefingLogService > v ) { this.briefingLog = v; return this; }
        Builder viewGate( final PageViewGate v ) { this.viewGate = v; return this; }
        Builder searchContext( final Supplier< com.wikantik.api.core.Context > v ) { this.searchContext = v; return this; }
        Builder publicIdentity( final Supplier< PublicIdentity > v ) { this.publicIdentity = v; return this; }
        Builder draftActive( final Predicate< String > v ) { this.draftActive = v; return this; }
        Builder referenceManager( final Supplier< ReferenceManager > v ) { this.referenceManager = v; return this; }

        Builder liveValues( final Supplier< com.wikantik.api.livevalues.LiveValues > v ) { this.liveValues = v; return this; }

        KnowledgeToolDeps build() {
            return new KnowledgeToolDeps( this );
        }
    }
}
