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
import java.util.Map;

/**
 * One item fetched from an external source, ready to become a derived page.
 *
 * <p>{@code content} is not copied: the connector hands over the array and must not change it afterwards, and a reader must not modify it.</p>
 *
 * @param sourceUri      the item's URI, unique within the connector; the key of its sync state
 * @param content        the raw bytes fetched
 * @param contentType    the media type of {@code content}
 * @param sourceMetadata free-form facts about the item, such as {@code source_url}
 * @param aclRefs        the source's access-control references for the item
 * @param contentHash    a hash of the content, compared with the stored one to detect change
 */
public record SourceItem(
    String sourceUri, byte[] content, String contentType,
    Map< String, Object > sourceMetadata, List< String > aclRefs, String contentHash ) {}
