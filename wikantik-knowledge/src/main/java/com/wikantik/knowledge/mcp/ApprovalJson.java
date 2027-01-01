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

import com.google.gson.JsonObject;
import com.wikantik.api.pagegraph.PageDescriptor;

import java.util.Map;

/** A page descriptor with its `approval` beside it, for one caller; the descriptor itself is shared and unchanged. */
final class ApprovalJson {

    private ApprovalJson() { }

    /** `page` itself when it has no approval, so that its answer is what it was; else its JSON with `approval`. */
    static Object beside( final PageDescriptor page, final Map< String, Object > approval ) {
        if ( approval == null ) {
            return page;
        }
        final JsonObject json = KnowledgeMcpUtils.GSON.toJsonTree( page ).getAsJsonObject();
        json.add( "approval", KnowledgeMcpUtils.GSON.toJsonTree( approval ) );
        return json;
    }

    /** {@code entry} with `approval` right before its member {@code member} (DPA-21); {@code entry} itself when it has none. */
    static JsonObject before( final JsonObject entry, final String member, final Map< String, Object > approval ) {
        if ( approval == null ) {
            return entry;
        }
        final JsonObject out = new JsonObject();
        entry.entrySet().forEach( e -> {
            if ( member.equals( e.getKey() ) ) {
                out.add( "approval", KnowledgeMcpUtils.GSON.toJsonTree( approval ) );
            }
            out.add( e.getKey(), e.getValue() );
        } );
        return out;
    }
}
