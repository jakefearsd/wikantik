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
package com.wikantik.importer;

import com.wikantik.api.core.Engine;
import com.wikantik.api.managers.AttachmentManager;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.pages.PageSaveHelper;
import com.wikantik.api.pages.SaveOutcome;
import com.wikantik.api.pages.SavedButPostSaveFailedException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

/** BH-A16: a save whose page was stored but whose post-save handling failed is a saved page, not a failure. */
class EngineImportPageSinkTest {

    @Test
    void a_post_save_failure_is_a_saved_page_with_a_warning() throws Exception {
        final PageSaveHelper helper = mock( PageSaveHelper.class );
        doThrow( new SavedButPostSaveFailedException( "Notes", new SaveOutcome( null, 1, false ),
                new IllegalStateException( "index down" ) ) )
                .when( helper ).saveText( eq( "Notes" ), anyString(), any() );
        final EngineImportPageSink sink = new EngineImportPageSink( mock( Engine.class ), mock( PageManager.class ),
                mock( AttachmentManager.class ), helper );

        final List< String > warnings = sink.savePage( "Notes", "body", Map.of(), "tester", "import" );

        // The cause stays in the server log; the caller gets the same generic text as REST and MCP saves (D5).
        assertEquals( List.of( "post_save_failed: " + SavedButPostSaveFailedException.CLIENT_WARNING ), warnings );
        assertFalse( warnings.get( 0 ).contains( "index down" ), warnings::toString );
        assertEquals( 1, warnings.size() );
    }
}
