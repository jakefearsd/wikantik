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
package com.wikantik.providers;

import com.wikantik.TestEngine;
import com.wikantik.api.core.Attachment;
import com.wikantik.api.spi.Wiki;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

/**
 * Bug-hunt proof: {@code AttachmentStorage.mangleName} is {@code TextUtil.urlEncodeUTF8}, which passes '/' and '.'
 * through unencoded (unlike {@code AbstractFileProvider.mangleName}, which adds {@code replace("/", "%2F")}). A parent
 * page name carrying {@code ../} therefore resolves outside the attachment storage directory. The provider is the last
 * line of containment and must refuse (or neutralise) it.
 */
class AttachmentStorageContainmentTest {

    private TestEngine engine;

    @AfterEach
    void tearDown() {
        if( engine != null ) {
            engine.stop();
        }
    }

    @Test
    void parentNameWithDotDotIsRefusedAndWritesNothingOutsideStorageDir( @TempDir final File root ) throws Exception {
        final File storage = new File( root, "storage" );
        Assertions.assertTrue( storage.mkdirs() );
        // the traversal needs one real first hop (any existing sub-directory of the storage dir)
        Assertions.assertTrue( new File( storage, "Real" ).mkdirs() );
        engine = TestEngine.build();
        final Properties props = new Properties();
        props.putAll( engine.getWikiProperties() );
        props.setProperty( BasicAttachmentProvider.PROP_STORAGEDIR, storage.getAbsolutePath() );
        final BasicAttachmentProvider provider = new BasicAttachmentProvider();
        provider.initialize( engine, props );

        final Attachment att = Wiki.contents().attachment( engine, "Real/../../escaped", "f.png" );
        try {
            provider.putAttachmentData( att, new ByteArrayInputStream( "x".getBytes( StandardCharsets.UTF_8 ) ) );
        } catch( final IOException | com.wikantik.api.exceptions.ProviderException expected ) {
            // refusing the name is the correct behaviour; the assertion below still checks nothing escaped
            Assertions.assertNotNull( expected.getMessage() == null ? "refused" : expected.getMessage() );
        }

        Assertions.assertFalse( new File( root, "escaped" + BasicAttachmentProvider.DIR_EXTENSION ).exists(),
                "attachment data was written outside the storage dir: " + new File( root, "escaped" + BasicAttachmentProvider.DIR_EXTENSION ) );
    }
}
