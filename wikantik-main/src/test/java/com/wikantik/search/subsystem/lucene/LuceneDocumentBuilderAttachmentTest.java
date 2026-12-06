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
package com.wikantik.search.subsystem.lucene;

import com.wikantik.api.core.Attachment;
import com.wikantik.api.managers.AttachmentManager;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LuceneDocumentBuilderAttachmentTest {

    private static String content( final String fileName ) throws Exception {
        final AttachmentManager am = mock( AttachmentManager.class );
        final Attachment att = mock( Attachment.class );
        when( att.getFileName() ).thenReturn( fileName );
        when( am.getAttachmentStream( att ) )
                .thenReturn( new ByteArrayInputStream( "body text".getBytes( StandardCharsets.UTF_8 ) ) );
        return new LuceneDocumentBuilder( am ).attachmentContent( att );
    }

    @Test
    void anHtmAttachmentIsIndexedForItsText() throws Exception {
        assertEquals( "page.htm body text", content( "page.htm" ) );
    }

    @Test
    void aNameMerelyEndingInHtmLettersIsNotIndexedForText() throws Exception {
        assertEquals( "report.foohtm", content( "report.foohtm" ) );
        assertEquals( "foohtm", content( "foohtm" ) );
    }

    @Test
    void everySuffixStartsWithADotAndNoneIsListedTwice() {
        for ( final String suffix : DefaultLuceneIndexer.SEARCHABLE_FILE_SUFFIXES ) {
            assertTrue( suffix.startsWith( "." ), suffix );
        }
        assertEquals( new HashSet<>( DefaultLuceneIndexer.SEARCHABLE_FILE_SUFFIXES ).size(),
                DefaultLuceneIndexer.SEARCHABLE_FILE_SUFFIXES.size() );
    }
}
