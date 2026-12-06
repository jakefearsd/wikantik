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
package com.wikantik.plugin;

import com.wikantik.api.core.Context;
import com.wikantik.api.pages.PageSorter;
import com.wikantik.page.subsystem.PageSubsystemBridge;
import com.wikantik.util.comparators.CollatorComparator;
import com.wikantik.util.comparators.HumanComparator;
import com.wikantik.util.comparators.JavaNaturalComparator;
import com.wikantik.util.comparators.LocaleComparator;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.text.Collator;
import java.text.ParseException;
import java.text.RuleBasedCollator;

/**
 * Resolves the {@code sortOrder} parameter of the referral plugins to a {@link PageSorter}. Falls back to the
 * wiki's configured sorter when the parameter is absent or is a collator rule string that does not parse.
 */
final class ReferralSorters {

    private static final Logger LOG = LogManager.getLogger( AbstractReferralPlugin.class );

    private ReferralSorters() {
    }

    /**
     * @param context the rendering context (supplies the engine for the configured default)
     * @param order   the {@code sortOrder} value: {@code human}, {@code java}, {@code locale}, a rule string, or null
     * @return the sorter to use
     */
    static PageSorter forOrder( final Context context, final String order ) {
        if( order == null || order.isEmpty() ) {
            // Use the configured comparator
            return configured( context );
        } else if( AbstractReferralPlugin.PARAM_SORTORDER_JAVA.equalsIgnoreCase( order ) ) {
            // use Java "natural" ordering
            return new PageSorter( JavaNaturalComparator.DEFAULT_JAVA_COMPARATOR );
        } else if( AbstractReferralPlugin.PARAM_SORTORDER_LOCALE.equalsIgnoreCase( order ) ) {
            // use this locale's ordering
            return new PageSorter( LocaleComparator.DEFAULT_LOCALE_COMPARATOR );
        } else if( AbstractReferralPlugin.PARAM_SORTORDER_HUMAN.equalsIgnoreCase( order ) ) {
            // use human ordering
            return new PageSorter( HumanComparator.DEFAULT_HUMAN_COMPARATOR );
        }
        try {
            final Collator collator = new RuleBasedCollator( order );
            collator.setStrength( Collator.PRIMARY );
            return new PageSorter( new CollatorComparator( collator ) );
        } catch( final ParseException pe ) {
            LOG.info( "Failed to parse requested collator - using default ordering", pe );
            return configured( context );
        }
    }

    private static PageSorter configured( final Context context ) {
        return PageSubsystemBridge.fromLegacyEngine( context.getEngine() ).pages().getPageSorter();
    }
}
