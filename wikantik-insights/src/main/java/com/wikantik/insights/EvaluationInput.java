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
package com.wikantik.insights;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Map;
import java.util.Set;

/**
 * Everything one {@link OpportunityEngine#evaluateGated} run reads, gathered so each
 * {@link OpportunityRule} takes a single argument and picks the fields it needs. Pure data; the
 * field meanings are those documented on the {@code @param} tags below. Build one with
 * {@link #builder()}.
 *
 * @param demandRows          retrieval demand rows (input for {@code AGENT_GAP})
 * @param visibilityRows      search-visibility rows (input for the three visibility-driven rules)
 * @param imported            opportunities imported unchanged from jakemon; never gated
 * @param pageFacts           page-state port for the rules that need page metadata
 * @param snoozes             active/inactive snooze rows
 * @param lastChangeByTarget  most recent change date per target, for the cooldown
 * @param siteImpressions28d  total site-wide impressions in the last 28 days, tested against the gate
 * @param calibratedTypes     opportunity types whose priority weight has been calibrated
 * @param curve               expected click-through-rate-by-position model
 * @param today               the date this evaluation runs
 * @param config              thresholds
 */
public record EvaluationInput( List<DemandRow> demandRows,
                        List<VisibilityRow> visibilityRows,
                        List<Opportunity> imported,
                        PageFacts pageFacts,
                        List<OpportunitySnooze> snoozes,
                        Map<String, LocalDate> lastChangeByTarget,
                        int siteImpressions28d,
                        Set<String> calibratedTypes,
                        ExpectedCtrCurve curve,
                        LocalDate today,
                        OpportunityEngineConfig config ) {

    /**
     * Starts a {@link Builder}. The record has eleven components, so callers name the ones they
     * set instead of passing eleven positional arguments of easily-confused types.
     *
     * @return a new builder holding the documented defaults
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Fluent builder for {@link EvaluationInput} with one setter per component, named after it.
     *
     * <p>The defaults deliberately reproduce {@link OpportunityEngine#evaluate}'s always-open
     * contract: with nothing set, the collections are empty, the traffic gate cannot close and
     * the default click-through-rate curve is used. {@code pageFacts}, {@code today} and
     * {@code config} have no sensible default (there is no neutral page store, date or threshold
     * set), so {@link #build()} rejects their absence rather than guessing.</p>
     *
     * <p>Not thread-safe; use one builder per evaluation.</p>
     */
    public static final class Builder {
        private List<DemandRow> demandRows = List.of();
        private List<VisibilityRow> visibilityRows = List.of();
        private List<Opportunity> imported = List.of();
        private PageFacts pageFacts;
        private List<OpportunitySnooze> snoozes = List.of();
        private Map<String, LocalDate> lastChangeByTarget = Map.of();
        private int siteImpressions28d = Integer.MAX_VALUE;
        private Set<String> calibratedTypes = Set.of();
        private ExpectedCtrCurve curve = ExpectedCtrCurve.defaultCurve();
        private LocalDate today;
        private OpportunityEngineConfig config;

        private Builder() {
        }

        /** @param v retrieval demand rows; default empty (no {@code AGENT_GAP} input) @return this */
        public Builder demandRows( final List<DemandRow> v ) {
            this.demandRows = v;
            return this;
        }

        /** @param v search-visibility rows; default empty (the visibility-driven rules find nothing) @return this */
        public Builder visibilityRows( final List<VisibilityRow> v ) {
            this.visibilityRows = v;
            return this;
        }

        /** @param v opportunities imported from jakemon; default empty @return this */
        public Builder imported( final List<Opportunity> v ) {
            this.imported = v;
            return this;
        }

        /** @param v page-state port; required, no default @return this */
        public Builder pageFacts( final PageFacts v ) {
            this.pageFacts = v;
            return this;
        }

        /** @param v snooze rows; default empty (nothing snoozed) @return this */
        public Builder snoozes( final List<OpportunitySnooze> v ) {
            this.snoozes = v;
            return this;
        }

        /** @param v last change date per target; default empty (no cooldown applies) @return this */
        public Builder lastChangeByTarget( final Map<String, LocalDate> v ) {
            this.lastChangeByTarget = v;
            return this;
        }

        /**
         * @param v site-wide impressions over 28 days; default {@link Integer#MAX_VALUE}, which
         *          keeps the traffic gate open exactly as {@link OpportunityEngine#evaluate} does
         * @return this
         */
        public Builder siteImpressions28d( final int v ) {
            this.siteImpressions28d = v;
            return this;
        }

        /** @param v calibrated opportunity types; default empty (every opportunity uncalibrated) @return this */
        public Builder calibratedTypes( final Set<String> v ) {
            this.calibratedTypes = v;
            return this;
        }

        /** @param v expected-CTR model; default {@link ExpectedCtrCurve#defaultCurve()} @return this */
        public Builder curve( final ExpectedCtrCurve v ) {
            this.curve = v;
            return this;
        }

        /** @param v the evaluation date; required, no default @return this */
        public Builder today( final LocalDate v ) {
            this.today = v;
            return this;
        }

        /** @param v thresholds; required, no default @return this */
        public Builder config( final OpportunityEngineConfig v ) {
            this.config = v;
            return this;
        }

        /**
         * Builds the input.
         *
         * @return the immutable input
         * @throws NullPointerException naming the field, if {@code pageFacts}, {@code today} or
         *                              {@code config} was not set
         */
        public EvaluationInput build() {
            return new EvaluationInput( demandRows, visibilityRows, imported,
                    Objects.requireNonNull( pageFacts, "pageFacts is required" ), snoozes,
                    lastChangeByTarget, siteImpressions28d, calibratedTypes, curve,
                    Objects.requireNonNull( today, "today is required" ),
                    Objects.requireNonNull( config, "config is required" ) );
        }
    }
}
