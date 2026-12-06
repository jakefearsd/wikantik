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
import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.identity.PublicIdentity;
import com.wikantik.api.livevalues.LiveValues;
import com.wikantik.api.managers.AttachmentManager;
import com.wikantik.auth.acl.AclDirectiveText;
import com.wikantik.parser.markdown.ReaderText;
import com.wikantik.util.FileUtil;
import com.wikantik.util.TextUtil;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.lucene.document.BinaryDocValuesField;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.StoredField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.util.BytesRef;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static com.wikantik.search.subsystem.lucene.DefaultLuceneIndexer.LUCENE_ATTACHMENTS;
import static com.wikantik.search.subsystem.lucene.DefaultLuceneIndexer.LUCENE_AUTHOR;
import static com.wikantik.search.subsystem.lucene.DefaultLuceneIndexer.LUCENE_ID;
import static com.wikantik.search.subsystem.lucene.DefaultLuceneIndexer.LUCENE_PAGE_CLUSTER;
import static com.wikantik.search.subsystem.lucene.DefaultLuceneIndexer.LUCENE_PAGE_CONTENTS;
import static com.wikantik.search.subsystem.lucene.DefaultLuceneIndexer.LUCENE_PAGE_KEYWORDS;
import static com.wikantik.search.subsystem.lucene.DefaultLuceneIndexer.LUCENE_PAGE_NAME;
import static com.wikantik.search.subsystem.lucene.DefaultLuceneIndexer.LUCENE_PAGE_SUMMARY;
import static com.wikantik.search.subsystem.lucene.DefaultLuceneIndexer.LUCENE_PAGE_TAGS;
import static com.wikantik.search.subsystem.lucene.DefaultLuceneIndexer.SEARCHABLE_FILE_SUFFIXES;

/**
 * Builds the Lucene {@link Document} for a page or attachment, and extracts attachment text.
 *
 * <p>Split from {@link DefaultLuceneIndexer} so that the field layout (names, stored/analysed flags, doc
 * values, live-value expansion) lives in one place, apart from the queue and commit machinery. The layout
 * must not change between releases: the production index is reused across them. Holds no index state, only
 * the services it reads; it never touches an {@code IndexWriter}.</p>
 */
final class LuceneDocumentBuilder {

    private static final Logger LOG = LogManager.getLogger( DefaultLuceneIndexer.class );

    private static final String PUNCTUATION_TO_SPACES =
            StringUtils.repeat( " ", TextUtil.PUNCTUATION_CHARS_ALLOWED.length() );

    private final AttachmentManager attachmentManager;

    /** {@code () -> null} until set: the Auth subsystem is built after the search manager initialises. */
    private volatile Supplier< PublicIdentity > publicIdentitySource = () -> null;

    /** {@code () -> null} (or a null result) analyses tokens verbatim. */
    private volatile Supplier< LiveValues > liveValuesSource = () -> null;

    LuceneDocumentBuilder( final AttachmentManager attachmentManager ) {
        this.attachmentManager = attachmentManager;
    }

    void setPublicIdentitySource( final Supplier< PublicIdentity > source ) {
        this.publicIdentitySource = source == null ? () -> null : source;
    }

    void setLiveValuesSource( final Supplier< LiveValues > source ) {
        this.liveValuesSource = source == null ? () -> null : source;
    }

    /**
     * Adds a field whose analysed text may differ from its stored text. With no token in play this is the plain
     * stored+analysed field; otherwise it is two fields of the same name, one stored-only holding the raw token
     * and one analysed-only holding the expanded value, so no reindex is needed when the value changes.
     */
    private static void addLiveField( final Document doc, final String name, final String raw, final String expanded ) {
        if( expanded == null || expanded.equals( raw ) ) {
            doc.add( new Field( name, raw, TextField.TYPE_STORED ) );
            return;
        }
        doc.add( new StoredField( name, raw ) );
        doc.add( new Field( name, expanded, TextField.TYPE_NOT_STORED ) );
    }

    /**
     * The author value to index: the display name for a stored login (legacy names unchanged), or {@code null}
     * — leaving the field out — when the identity service is not available yet, so a login is never written to
     * the index (searching for an email would otherwise reveal who edited what).
     */
    private String indexedAuthor( final Page page ) {
        final String stored = page.getAuthor();
        if ( stored == null ) {
            return null;
        }
        final PublicIdentity identity = publicIdentitySource.get();
        if ( identity == null ) {
            LOG.debug( "No identity service yet; author of '{}' is left out of the search index", page.getName() );
            return null;
        }
        return identity.displayName( stored );
    }

    /**
     * Builds the document for {@code page}; an empty document when {@code text} is {@code null}.
     *
     * @param page the page or attachment
     * @param text its text, which may carry frontmatter
     * @return the document, not yet written anywhere
     */
    Document build( final Page page, final String text ) {
        LOG.debug( "Indexing {}...", page.getName() );
        final Document doc = new Document();
        if ( text == null ) {
            return doc;
        }

        // Access-rule directives name people by login and are not searchable content; indexing the text
        // without them keeps them out of hits and highlighted snippets. The frontmatter parse below still
        // reads the original text.
        final String indexedText = ReaderText.derived( AclDirectiveText.strip( text ) )
                .replace( "__", " " ); // be nice to Language Analyzers - cfr. JSPWIKI-893

        Field field = new Field( LUCENE_ID, page.getName(), StringField.TYPE_STORED );
        doc.add( field );
        // Columnar copy of the id for the search read path: DefaultLuceneSearcher
        // reads it back via DocValues, which needs no stored-fields block
        // decompression — the per-hit cost that dominated search CPU + allocation
        // when highlighting is off (the default). The stored field above is kept
        // for the highlighting path and as a fallback for pre-DocValues segments.
        doc.add( new BinaryDocValuesField( LUCENE_ID, new BytesRef( page.getName() ) ) );

        final LiveValues liveValues = liveValuesSource.get();
        addLiveField( doc, LUCENE_PAGE_CONTENTS, indexedText,
                liveValues == null ? null : liveValues.expandBody( indexedText ) );

        final String unTokenizedTitle = StringUtils.replaceChars(
                page.getName(), TextUtil.PUNCTUATION_CHARS_ALLOWED, PUNCTUATION_TO_SPACES );
        field = new Field( LUCENE_PAGE_NAME,
                TextUtil.beautifyString( page.getName() ) + " " + unTokenizedTitle,
                TextField.TYPE_STORED );
        doc.add( field );

        final String author = indexedAuthor( page );
        if ( author != null ) {
            field = new Field( LUCENE_AUTHOR, author, TextField.TYPE_STORED );
            doc.add( field );
        }

        try {
            final List<Attachment> attachments = attachmentManager.listAttachments( page );
            final String attachmentNames = attachments.stream()
                    .map( att -> att.getName() + ";" )
                    .collect( Collectors.joining() );
            field = new Field( LUCENE_ATTACHMENTS, attachmentNames, TextField.TYPE_STORED );
            doc.add( field );
        } catch ( final ProviderException e ) {
            // LOG.error justified: attachment list failure during indexing; document may be missing attachment field.
            LOG.error( "Failed to get attachments for page", e );
        }

        if ( page.getAttribute( "keywords" ) != null ) {
            field = new Field( LUCENE_PAGE_KEYWORDS,
                    page.getAttribute( "keywords" ).toString(), TextField.TYPE_STORED );
            doc.add( field );
        }

        try {
            final com.wikantik.api.frontmatter.ParsedPage parsed =
                    com.wikantik.api.frontmatter.FrontmatterParser.parse( text );
            final java.util.Map<String, Object> metadata = parsed.metadata();

            // Frontmatter tags plus inline #tags (Obsidian phase 4), normalised and de-duplicated: the tags for finding.
            final Object tags = metadata.get( "tags" );
            final List< String > written = tags instanceof java.util.List<?> tagList
                    ? tagList.stream().filter( java.util.Objects::nonNull ).map( Object::toString ).toList() : List.of();
            final List< String > findable = com.wikantik.api.markdown.InlineTagSyntax.findableTags( written,
                    com.wikantik.parser.markdown.ReaderTags.written( parsed.body() ) );
            if ( !findable.isEmpty() ) {
                doc.add( new Field( LUCENE_PAGE_TAGS, String.join( " ", findable ), TextField.TYPE_STORED ) );
            }

            final Object cluster = metadata.get( "cluster" );
            if ( cluster != null ) {
                doc.add( new Field( LUCENE_PAGE_CLUSTER, cluster.toString(), TextField.TYPE_STORED ) );
            }

            final Object summary = metadata.get( "summary" );
            if ( summary != null ) {
                final String rawSummary = summary.toString();
                addLiveField( doc, LUCENE_PAGE_SUMMARY, rawSummary,
                        liveValues == null ? null : liveValues.expandText( rawSummary ) );
            }
        } catch ( final Exception e ) {
            LOG.debug( "Could not parse frontmatter for indexing {}: {}", page.getName(), e.getMessage() );
        }

        return doc;
    }

    String attachmentContent( final String attachmentName, final int version ) {
        try {
            final Attachment att = attachmentManager.getAttachmentInfo( attachmentName, version );
            if ( att != null ) {
                return attachmentContent( att );
            }
        } catch ( final ProviderException e ) {
            // LOG.error justified: attachment info unavailable; content will be excluded from search index.
            LOG.error( "Attachment cannot be loaded", e );
        }
        return null;
    }

    String attachmentContent( final Attachment att ) {
        final String filename = att.getFileName();
        final boolean searchSuffix = SEARCHABLE_FILE_SUFFIXES.stream().anyMatch( filename::endsWith );
        if ( searchSuffix ) {
            try ( InputStream attStream = attachmentManager.getAttachmentStream( att );
                  StringWriter sout = new StringWriter() ) {
                FileUtil.copyContents( new InputStreamReader( attStream, StandardCharsets.UTF_8 ), sout );
                return filename + " " + sout;
            } catch ( final ProviderException | IOException e ) {
                // LOG.error justified: attachment stream failure; only filename will be indexed for this attachment.
                LOG.error( "Attachment cannot be loaded", e );
            }
        }
        return filename;
    }
}
