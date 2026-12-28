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

/**
 * Decides whether a {@code /knowledge-mcp} caller may view a given page.
 *
 * <p>There are two production gates, both built once at startup in {@link KnowledgeMcpInitializer} from a
 * request-free session and {@code PermissionFilter.canAccessQuietly(..., "view")}: one for an anonymous <b>guest</b>,
 * who sees publicly-viewable pages, and one for a <b>coding agent</b>, who also sees private clusters
 * ({@code WikiSession.agentReaderSession}). Each tool is built once per gate, and {@link CallerView} picks the set for
 * every call from the caller's key; a tool itself never asks who is calling. Neither gate opens a page whose own
 * access rule keeps guests out; that content needs the privileged {@code /wikantik-admin-mcp} surface.
 */
@FunctionalInterface
public interface PageViewGate {

    /**
     * @param slug the page slug / name
     * @return {@code true} if the caller may view the page; the production gates answer {@code false} for a
     *         null or blank slug, while {@link #ALLOW_ALL} answers {@code true} for everything
     */
    boolean canView( String slug );

    /**
     * Permits every page. Used as the backward-compatible default for the existing tool
     * constructors and in tests that are not exercising ACLs. The startup wiring never
     * uses it: it injects a guest-backed gate, or {@link #DENY_ALL} when that cannot be built.
     */
    PageViewGate ALLOW_ALL = slug -> true;

    /** Hides every page. The startup wiring falls back to it when no guest session can be built. */
    PageViewGate DENY_ALL = slug -> false;
}
