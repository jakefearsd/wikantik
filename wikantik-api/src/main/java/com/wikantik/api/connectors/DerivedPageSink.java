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
package com.wikantik.api.connectors;

/** Port the orchestrator uses to write/delete derived pages. Implemented in wikantik-main. */
public interface DerivedPageSink {
    /**
     * Writes {@code item} as a derived page, named from the connector's page prefix and the item's source URI.
     *
     * @return what happened to the page; a failure is reported as {@link IngestOutcome.Status#FAILED}
     */
    IngestOutcome ingest( String connectorId, SourceItem item );

    /**
     * Deletes the derived page. A failure, including a refusal, is logged and not thrown.
     *
     * @return {@code true} if the page was deleted; {@code false} if it was not, so the caller must keep
     *         track of it and try again later
     */
    boolean delete( String pageName );
}
