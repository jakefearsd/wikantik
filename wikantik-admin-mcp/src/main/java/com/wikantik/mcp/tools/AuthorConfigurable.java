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
package com.wikantik.mcp.tools;

/**
 * Interface for MCP tools that accept a default author name,
 * typically resolved from the MCP client info. Marks a tool as a write surface: {@code McpServerInitializer} binds the
 * caller's name for the call through {@link CallerIdentity} and audits the call as {@code surface=write}. It no longer
 * calls {@link #setDefaultAuthor}: one tool instance serves every client, so the name must not be kept on the tool.
 */
public interface AuthorConfigurable {

    /** Sets the author to attribute writes to; a null or blank name must not replace the current author. */
    void setDefaultAuthor( String author );
}
