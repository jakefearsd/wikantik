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
package com.wikantik.page.subsystem.lifecycle;

import com.wikantik.TestEngine;
import com.wikantik.api.exceptions.WikiException;
import com.wikantik.providers.AbstractFileProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * BH-A1: a page whose file exists but cannot be read is not a missing page. A save over it must fail and leave the
 * stored text alone, instead of reading it as empty and replacing text nobody could see.
 */
class SaveOverUnreadablePageTest {

    private static final String PAGE = "UnreadableSaveTarget";

    private TestEngine engine;
    private File pageFile;

    @AfterEach
    void tearDown() {
        if( pageFile != null ) {
            pageFile.setReadable( true );
        }
        if( engine != null ) {
            engine.deleteTestPage( PAGE );
            engine.stop();
        }
    }

    @ParameterizedTest
    @ValueSource( strings = { "/wikantik-custom.properties", "/wikantik-vers-custom.properties" } )
    void saveOverAnUnreadablePageFailsAndKeepsItsText( final String properties ) throws Exception {
        engine = TestEngine.build( TestEngine.getTestProperties( properties ) );
        final File pageDir = new File( engine.getWikiProperties().getProperty( AbstractFileProvider.PROP_PAGEDIR ) );
        pageFile = new File( pageDir, PAGE + AbstractFileProvider.MARKDOWN_EXT );
        Files.writeString( pageFile.toPath(), "precious text", StandardCharsets.UTF_8 );
        pageFile.setReadable( false );
        Assumptions.assumeFalse( pageFile.canRead(), "permission bits not enforced here (running as root?)" );

        assertThrows( WikiException.class, () -> engine.saveText( PAGE, "a new page, as the editor believed" ) );

        pageFile.setReadable( true );
        assertEquals( "precious text", Files.readString( pageFile.toPath(), StandardCharsets.UTF_8 ) );
    }
}
