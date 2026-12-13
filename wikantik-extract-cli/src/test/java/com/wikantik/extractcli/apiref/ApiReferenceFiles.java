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
package com.wikantik.extractcli.apiref;

import java.nio.file.Files;
import java.nio.file.Path;

/** Locates the repository root for the tests that read files outside the module's {@code src/}. */
final class ApiReferenceFiles {

    private ApiReferenceFiles() {}

    /** The repository root, or {@code null} when the working directory is not inside it. */
    static Path repoRoot() {
        Path cursor = Path.of( "" ).toAbsolutePath();
        while ( cursor != null ) {
            if ( Files.isDirectory( cursor.resolve( "bin/db/migrations" ) ) ) {
                return cursor;
            }
            cursor = cursor.getParent();
        }
        return null;
    }
}
