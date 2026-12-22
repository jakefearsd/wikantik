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
package com.wikantik.render.subsystem;

import com.wikantik.api.core.Engine;
import com.wikantik.auth.subsystem.AuthSubsystem;
import com.wikantik.core.subsystem.CoreSubsystem;
import com.wikantik.diff.DifferenceManager;
import com.wikantik.filters.FilterManager;
import com.wikantik.page.subsystem.PageSubsystem;
import com.wikantik.plugin.PluginManager;
import com.wikantik.render.RenderingManager;
import com.wikantik.render.subsystem.spam.SpamExternalSignals;
import com.wikantik.render.subsystem.spam.SpamPatternMatcher;
import com.wikantik.render.subsystem.spam.SpamPolicy;
import com.wikantik.render.subsystem.spam.SpamRateLimiter;

/**
 * Namespace for the Rendering subsystem's input and output contracts.
 *
 * <p>See {@code docs/superpowers/specs/2026-05-05-wikantik-main-decomposition-design.md}.</p>
 *
 * <p>Rendering walls off the parser / plugin / filter / diff pipeline
 * behind a typed {@link Services} surface: the four manager-level objects
 * ({@link RenderingManager}, {@link PluginManager}, {@link FilterManager},
 * {@link DifferenceManager}) and the four helpers {@code SpamFilter} is
 * decomposed into ({@link SpamRateLimiter}, {@link SpamPatternMatcher},
 * {@link SpamExternalSignals}, {@link SpamPolicy}).</p>
 */
public final class RenderingSubsystem {

    private RenderingSubsystem() {}

    /**
     * What the Rendering subsystem requires from upstream.
     *
     * <p>{@code engine} is the legacy seam — filter registration and
     * plugin instantiation still go through {@link Engine#getManager}
     * during boot. Subsequent phases narrow this.</p>
     */
    public record Deps(
        CoreSubsystem.Services core,
        AuthSubsystem.Services auth,
        PageSubsystem.Services page,
        Engine engine
    ) {}

    /**
     * What the Rendering subsystem exposes to downstream consumers.
     *
     * <p>The first four fields ({@code renderingManager},
     * {@code pluginManager}, {@code filterManager},
     * {@code differenceManager}) are non-null after a successful
     * {@link RenderingSubsystemFactory#create} call. The four spam helper
     * fields come from the registered {@code SpamFilter} and are {@code null} when there is none.</p>
     */
    public record Services(
        // Manager-level interfaces:
        RenderingManager   renderingManager,
        PluginManager      pluginManager,
        FilterManager      filterManager,
        DifferenceManager  differenceManager,

        // Decomposed SpamFilter helpers:
        SpamRateLimiter     spamRateLimiter,
        SpamPatternMatcher  spamPatternMatcher,
        SpamExternalSignals spamExternalSignals,
        SpamPolicy          spamPolicy
    ) {}
}
