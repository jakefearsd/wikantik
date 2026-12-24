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

import com.wikantik.api.bundle.BundleAssemblyService;
import com.wikantik.knowledge.bundle.BundleHarnessAdapter;
import com.wikantik.util.TextUtil;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;

/** Single derivation point for the {@link BundleEvalScheduler}, mirroring {@code BundleServiceWiring}.
 *  Returns {@code null} when no bundle service is available; otherwise builds a scheduler that is
 *  started by the caller. Interval 0 (default) yields a scheduler whose {@code start()} is a no-op. */
public final class BundleEvalWiring {

    private static final Logger LOG = LogManager.getLogger( BundleEvalWiring.class );

    private static final String DEFAULT_CORPUS = "eval/bundle-corpus/queries.csv";
    private static final int DEFAULT_PRECISION_K = 12;
    private static final String DEFAULT_EXTRA_CORPORA =
        "eval/bundle-corpus/queries-external.csv,eval/bundle-corpus/queries-absent.csv";

    private BundleEvalWiring() {}

    /**
     * @return a scheduler for the live bundle service, to be started by the caller; {@code null} when
     *         {@code bundleService} is null. Its write seam is the {@link BundleEvalRunDao#insert} method
     *         reference, so the DAO itself stays final and unseen by the scheduler.
     */
    public static BundleEvalScheduler build( final BundleAssemblyService bundleService, final DataSource dataSource,
                                             final Properties props ) {
        if ( bundleService == null ) {
            LOG.debug( "bundle service not wired — bundle-eval scheduler unavailable" );
            return null;
        }
        final long interval = (long) TextUtil.getDoubleProperty( props, "wikantik.bundle.eval.interval.hours", 0 );
        final int precisionK = (int) TextUtil.getDoubleProperty( props, "wikantik.bundle.eval.precision_k", DEFAULT_PRECISION_K );
        final String corpus = props == null ? DEFAULT_CORPUS
            : props.getProperty( "wikantik.bundle.eval.corpus", DEFAULT_CORPUS );
        final List< Path > extraCorpora = Arrays.stream( TextUtil.getStringProperty( props,
                "wikantik.bundle.eval.extra_corpora", DEFAULT_EXTRA_CORPORA ).split( "," ) )
            .map( String::trim ).filter( x -> !x.isEmpty() ).map( Path::of ).toList();
        final BundleEvalThresholds thresholds = loadThresholds( corpus, interval > 0 );
        final String configId = props == null ? "unknown"
            : props.getProperty( "wikantik.applicationName", "wikantik" );
        final BundleEvalScheduler scheduler = new BundleEvalScheduler(
            new BundleHarnessAdapter( bundleService ), Path.of( corpus ), extraCorpora,
            thresholds, new BundleEvalRunDao( dataSource )::insert, configId, precisionK, interval );
        scheduler.setMayRun( com.wikantik.ha.Ha::isActive );
        return scheduler;
    }

    /**
     * Loads thresholds from the sibling thresholds.properties next to the corpus; floors default to 0.0. A missing file
     * is worth a warning only when the evaluation is {@code scheduled}.
     */
    private static BundleEvalThresholds loadThresholds( final String corpusCsv, final boolean scheduled ) {
        final Path p = Path.of( corpusCsv ).resolveSibling( "thresholds.properties" );
        final Properties t = new Properties();
        try ( var in = java.nio.file.Files.newInputStream( p ) ) {
            t.load( in );
        } catch ( final java.io.IOException e ) {
            LOG.log( scheduled ? Level.WARN : Level.DEBUG, "bundle-eval thresholds not loaded from {} ({}); using 0.0 floors", p, e.getMessage() );
        }
        return BundleEvalThresholds.fromProperties( t );
    }
}
