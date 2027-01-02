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
package com.wikantik.architecture;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import com.wikantik.api.observability.TraceHeaders;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * T-1 (SA-114): a trace id goes only to the suite's own products, at an address that is a setting; never to Google,
 * GitHub, an embedder or a crawled site. Reader analytics is the only such call this wiki makes. A new one is added here
 * by name.
 */
@AnalyzeClasses(
    packages = "com.wikantik",
    importOptions = { ImportOption.DoNotIncludeTests.class, NoTestJars.class }
)
class OutgoingTraceArchTest {

    @ArchTest
    static final ArchRule only_calls_to_the_suites_products_carry_the_trace =
        noClasses()
            .that().resideOutsideOfPackage( "com.wikantik.http.analytics.." )
            .should().callMethod( TraceHeaders.class, "outbound" )
            .as( "T-1: only calls to the suite's own products carry TraceHeaders.outbound() (SA-114)" );
}
