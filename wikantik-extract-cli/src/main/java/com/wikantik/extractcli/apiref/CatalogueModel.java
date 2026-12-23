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
package com.wikantik.extractcli.apiref;

import java.util.List;

/**
 * The validated in-memory form of {@code docs/api-reference/catalogue/*.json}. No list is ever
 * {@code null}, and optional text is the empty string.
 */
public final class CatalogueModel {

    private CatalogueModel() {}

    /** One request parameter. */
    public record Param( String name, String in, boolean required, String defaultValue, String description ) {}

    /** One field of the response body. */
    public record ResponseField( String field, String type, String description ) {}

    /** One error status an endpoint answers and the condition that causes it. */
    public record ErrorRow( int status, String when ) {}

    /** A real request and its trimmed response. */
    public record Example( String request, String response ) {}

    /** One endpoint: a method on a path, served by the servlet mapped at {@code pattern}. */
    public record Endpoint( String method, String path, String pattern, String summary, String auth, String authNote,
                            String rateTier, List< Param > params, List< ResponseField > response,
                            List< ErrorRow > errors, Example example, String source ) {

        /** The heading text and the identity of the endpoint: {@code METHOD /path}. */
        public String key() {
            return method + " " + path;
        }
    }

    /** One catalogue file: a titled group of endpoints. */
    public record Area( String area, int order, String intro, List< Endpoint > endpoints, String file ) {}

    /** One {@code exclusions.json} entry: a served url-pattern deliberately not catalogued. */
    public record Exclusion( String pattern, String reason ) {}
}
