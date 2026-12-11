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
package com.wikantik.rest;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class AdminOverviewEmbeddingsPctTest {

    @Test
    void shareIsOfChunksNotPages() {
        // 1,181 embedding rows against 1,199 pages used to print 98%; against 18,000 chunks it is 6%.
        assertEquals( 6, AdminOverviewResource.embeddingsPct( 1_181, 18_000 ) );
    }

    @Test
    void neverExceedsOneHundred() {
        assertEquals( 100, AdminOverviewResource.embeddingsPct( 2_000, 1_000 ) );
    }

    @Test
    void noChunksOrNoEmbeddingsIsZero() {
        assertEquals( 0, AdminOverviewResource.embeddingsPct( 50, 0 ) );
        assertEquals( 0, AdminOverviewResource.embeddingsPct( 0, 500 ) );
    }
}
