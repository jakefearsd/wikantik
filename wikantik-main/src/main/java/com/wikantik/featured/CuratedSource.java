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

import java.util.List;

/** The curated ids, in the order the owner set. */
public final class CuratedSource implements CurationSource {

    @Override
    public String name() {
        return "curated";
    }

    @Override
    public List< String > rank( final CurationConfig config, final int limit ) {
        return config.curated().stream().map( CuratedEntry::id ).limit( Math.max( 0, limit ) ).toList();
    }
}
