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
package com.wikantik.knowledge.eval;

import java.util.function.BooleanSupplier;
import com.wikantik.api.eval.BundleEvalQuestion;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Periodically runs the frozen bundle-eval corpus against the live bundle path, persists the
 *  result, and logs a regression alert when recall falls below a threshold floor. Disabled when
 *  {@code intervalHours <= 0}. {@link #runOnce} never throws — a failed eval must not affect the app. */
public final class BundleEvalScheduler {

    private static final Logger LOG = LogManager.getLogger( BundleEvalScheduler.class );

    private final BundleEvalRunner.BundleRetriever retriever;
    private final Path corpusCsv;
    private final List< Path > extraCorpora;
    private final BundleEvalThresholds thresholds;
    private final Consumer< BundleEvalRun > runWriter;
    private final String configId;
    private final int precisionK;
    private final long intervalHours;
    /** Guarded by {@code this}: set by {@link #start}, cleared by {@link #stop}. */
    private ScheduledExecutorService executor;
    /** Role gate (blue/green stage C): checked per run; {@code Ha::isActive} in production. */
    private volatile BooleanSupplier mayRun = () -> true;

    /** Installs the role gate; the default is always-true. */
    public void setMayRun( final BooleanSupplier mayRun ) {
        this.mayRun = java.util.Objects.requireNonNull( mayRun, "mayRun" );
    }

    public BundleEvalScheduler( final BundleEvalRunner.BundleRetriever retriever, final Path corpusCsv,
                                final BundleEvalThresholds thresholds, final Consumer< BundleEvalRun > runWriter,
                                final String configId, final int precisionK, final long intervalHours ) {
        this( retriever, corpusCsv, List.of(), thresholds, runWriter, configId, precisionK, intervalHours );
    }

    /** As above, with extra corpus files loaded after the main one; a missing extra file is skipped with a WARN. */
    public BundleEvalScheduler( final BundleEvalRunner.BundleRetriever retriever, final Path corpusCsv,
                                final List< Path > extraCorpora,
                                final BundleEvalThresholds thresholds, final Consumer< BundleEvalRun > runWriter,
                                final String configId, final int precisionK, final long intervalHours ) {
        this.retriever = retriever;
        this.corpusCsv = corpusCsv;
        this.extraCorpora = List.copyOf( extraCorpora );
        this.thresholds = thresholds;
        this.runWriter = runWriter;
        this.configId = configId;
        this.precisionK = precisionK;
        this.intervalHours = intervalHours;
    }

    /** Starts the timer (no-op when {@code intervalHours <= 0}). First run is one interval out. */
    public synchronized void start() {
        if ( intervalHours <= 0 ) {
            LOG.info( "bundle-eval scheduler disabled (interval={}h)", intervalHours );
            return;
        }
        executor = Executors.newSingleThreadScheduledExecutor( r -> {
            final Thread t = new Thread( r, "wikantik-bundle-eval-scheduler" );
            t.setDaemon( true );
            return t;
        } );
        executor.scheduleAtFixedRate( this::runOnce, intervalHours, intervalHours, TimeUnit.HOURS );
        LOG.info( "bundle-eval scheduler started (every {}h, precisionK={})", intervalHours, precisionK );
    }

    /** One scheduled tick: load corpus → run → check → persist → alert. Never throws. */
    void runOnce() {
        if ( !mayRun.getAsBoolean() ) {
            LOG.debug( "bundle-eval run skipped: container is not active" );
            return;
        }
        try {
            final List< BundleEvalQuestion > corpus = new ArrayList<>( BundleCorpusLoader.load( corpusCsv ) );
            for ( final Path extra : extraCorpora ) {
                if ( !Files.isReadable( extra ) ) {
                    LOG.warn( "bundle-eval extra corpus {} is missing or unreadable; continuing without it", extra );
                    continue;
                }
                try {
                    corpus.addAll( BundleCorpusLoader.load( extra ) );
                } catch ( final RuntimeException e ) {
                    LOG.warn( "bundle-eval extra corpus {} could not be loaded; continuing without it: {}",
                        extra, e.getMessage(), e );
                }
            }
            if ( corpus.isEmpty() ) {
                LOG.warn( "bundle-eval corpus empty at {}; skipping run", corpusCsv );
                return;
            }
            final BundleEvalReport report = new BundleEvalRunner( retriever, precisionK ).run( corpus );
            final BundleEvalRegressionCheck.RegressionResult res =
                BundleEvalRegressionCheck.evaluate( report, thresholds );
            runWriter.accept( BundleEvalRun.from( report, configId, res.regression() ) );
            if ( res.regression() ) {
                LOG.warn( "BUNDLE-EVAL REGRESSION (configId={}, questions={}): {}",
                    configId, report.questionsScored(), res.detail() );
            } else {
                LOG.info( "bundle-eval ok (configId={}, overallRecall={}, questions={})",
                    configId, String.format( java.util.Locale.ROOT, "%.3f", report.overallRecall() ), report.questionsScored() );
            }
        } catch ( final Exception e ) {
            LOG.warn( "bundle-eval run failed: {}", e.getMessage(), e );
        }
    }

    public synchronized void stop() {
        if ( executor != null ) {
            executor.shutdownNow();
            executor = null;
        }
    }
}
