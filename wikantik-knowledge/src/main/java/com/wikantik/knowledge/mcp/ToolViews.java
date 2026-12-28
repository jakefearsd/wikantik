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

import com.wikantik.mcp.tools.McpTool;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The knowledge tools built twice over the same services, once per {@link CallerView}. A tool holds its view for life,
 * so nothing about one caller is ever set on an object another caller uses; a call only chooses which object runs.
 */
final class ToolViews {

    private final List< McpTool > guest;
    private final Map< String, McpTool > guestByName;
    private final Map< String, McpTool > agentByName;

    /** @param agent the agent set, or an empty list when the agent view could not be built: agents then read as guests */
    ToolViews( final List< McpTool > guest, final List< McpTool > agent ) {
        this.guest = List.copyOf( guest );
        this.guestByName = byName( guest );
        this.agentByName = byName( agent );
    }

    /** The guest set; its names and definitions are what the endpoint advertises to everyone. */
    List< McpTool > guest() {
        return guest;
    }

    /** The tool called {@code name} for {@code view}; the guest one when there is no agent counterpart. */
    McpTool pick( final String name, final CallerView view ) {
        final McpTool forGuest = guestByName.get( name );
        return view == CallerView.AGENT ? agentByName.getOrDefault( name, forGuest ) : forGuest;
    }

    private static Map< String, McpTool > byName( final List< McpTool > tools ) {
        return tools.stream().collect( Collectors.toUnmodifiableMap( McpTool::name, Function.identity() ) );
    }
}
