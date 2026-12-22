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

import java.util.List;

/**
 * One batch from {@link SourceConnector#poll}: changed items, deletions, next cursor, drain flag.
 *
 * @param items          items that are new or changed since the cursor
 * @param tombstonedUris source URIs known to be gone, to be deleted with their derived pages
 * @param nextCursor     the checkpoint to persist after the batch is ingested
 * @param complete       true when this batch is a trustworthy and complete snapshot, so that an absent item may be
 *                       treated as deleted; see {@link SourceConnector#poll}
 */
public record SyncBatch(
    List< SourceItem > items, List< String > tombstonedUris,
    SyncCursor nextCursor, boolean complete ) {}
