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
import com.tngtech.archunit.core.importer.Location;

import java.util.regex.Pattern;

/**
 * Leaves out wikantik-main's own test classes, which are on this module's classpath as a jar (for {@code TestEngine}).
 * {@link DoNotIncludeTests} recognises test classes only by their folder.
 */
final class WithoutMainTestJar implements ImportOption {

    private static final Pattern MAIN_TESTS = Pattern.compile( ".*/wikantik-main[^/]*-tests\\.jar!.*" );

    @Override
    public boolean includes( final Location location ) {
        return !location.matches( MAIN_TESTS );
    }
}
