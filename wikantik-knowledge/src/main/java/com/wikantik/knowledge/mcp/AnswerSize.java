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
 * The size of a tool answer an agent still receives. A client writes a larger one to a file and gives the agent its
 * path, or refuses it. Claude Code does so above 50,000 characters; measured over three weeks of calls, every answer
 * up to 46,000 arrived.
 */
final class AnswerSize {

    /** Most characters of JSON in one answer. */
    static final int MAX_CHARS = 45_000;

    private AnswerSize() { }

    /** The characters {@code value} takes in an answer. */
    static int of( final Object value ) {
        return KnowledgeMcpUtils.GSON.toJson( value ).length();
    }
}
