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
package com.wikantik.ingest;

import java.io.InputStream;

/** Extracts a markdown body from a source document stream. Pure — no wiki coupling. */
public interface SourceExtractor {
    /**
     * @param filename    original file name, used as a type-detection hint and in messages; may be null
     * @param contentType MIME type hint; may be null
     * @throws ExtractionException if the document cannot be parsed or exceeds the extractor's time bound
     */
    ExtractionResult extract( InputStream source, String contentType, String filename ) throws ExtractionException;

    /** Whether this extractor handles the given MIME type. */
    boolean supports( String contentType );
}
