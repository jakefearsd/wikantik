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
package com.wikantik.knowledge.bundle;

import com.wikantik.auth.apikeys.ApiKeyService;
import com.wikantik.knowledge.eval.BundleMetricsCalculator;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Pins the lower-case hex SHA-256 helpers to known digests so a formatting rewrite cannot change them. */
class Sha256HexPinTest {

    private static final String ABC = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
    private static final String EMPTY = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

    @Test
    void bundleAssemblyService() {
        assertEquals( ABC, DefaultBundleAssemblyService.sha256( "abc" ) );
        assertEquals( EMPTY, DefaultBundleAssemblyService.sha256( "" ) );
    }

    @Test
    void bundleMetricsCalculator() {
        assertEquals( ABC, BundleMetricsCalculator.sha256( "abc" ) );
        assertEquals( EMPTY, BundleMetricsCalculator.sha256( "" ) );
    }

    @Test
    void apiKeyService() {
        assertEquals( ABC, ApiKeyService.sha256Hex( "abc" ) );
        assertEquals( EMPTY, ApiKeyService.sha256Hex( "" ) );
    }
}
