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
package com.wikantik.featured;

import java.util.Optional;

/** Live page facts the selection needs; {@code EnginePageCatalog} implements it over the structural index and the eligibility rule. */
public interface PageCatalog {

    /** The current slug, title and summary for a canonical id, or empty. */
    Optional< FeaturedPage > resolve( String canonicalId );

    /** Whether the page may be shown to everyone. */
    boolean eligible( String slug );

    /** The canonical id of a page by its current slug, or empty. */
    Optional< String > canonicalIdOf( String slug );
}
