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
package com.wikantik.api.eval;

/** The question kinds in the evaluation corpus: three baseline kinds plus external, absent and paraphrase probes. */
public enum BundleCategory {
    /** Plain semantic-similarity question — dense retrieval's home turf. */
    SIMILARITY,
    /** Relational / multi-hop — the answer depends on how several pages or facts relate (ADR-0002). */
    RELATIONAL,
    /** Answer straddles a chunk/section boundary — the parent-child trigger evidence. */
    BOUNDARY,
    /** Question written outside the project, gold judged by an independent grader. */
    EXTERNAL,
    /** Probe the wiki cannot answer: no gold section exists, so the bundle should say it is unsure. */
    ABSENT,
    /** A baseline question reworded so it shares few terms with its gold section. */
    PARAPHRASE,
    /** Short identifier or code-symbol query (a config key, a class name) whose gold is the section that defines it. */
    IDENTIFIER;

    /** True for the three kinds the regression thresholds and the stored run columns cover. */
    public boolean isBaseline() {
        return this == SIMILARITY || this == RELATIONAL || this == BOUNDARY;
    }

    /** False only for {@link #ABSENT}, whose questions have an empty gold list. */
    public boolean hasGold() {
        return this != ABSENT;
    }
}
