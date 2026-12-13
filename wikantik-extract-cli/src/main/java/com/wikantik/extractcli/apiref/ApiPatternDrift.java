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

import org.w3c.dom.Document;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;

/**
 * Compares the HTTP URL patterns {@code web.xml} serves with the patterns the API catalogue covers, so a new
 * {@code /api/} or {@code /tools/} mapping cannot ship undocumented and a catalogue entry cannot outlive its mapping.
 */
public final class ApiPatternDrift {

    private static final String[] API_PREFIXES = { "/api/", "/tools/" };

    private ApiPatternDrift() {}

    /**
     * Every {@code <url-pattern>} in {@code webXml} (servlet and filter mappings alike) that starts with
     * {@code /api/} or {@code /tools/}.
     */
    public static Set< String > apiPatterns( final Path webXml ) throws IOException {
        final Set< String > all = allPatterns( webXml );
        final Set< String > api = new TreeSet<>();
        for ( final String pattern : all ) {
            if ( isApiPattern( pattern ) ) {
                api.add( pattern );
            }
        }
        return api;
    }

    /** Every {@code <url-pattern>} in {@code webXml}, whatever it maps. */
    public static Set< String > allPatterns( final Path webXml ) throws IOException {
        try ( InputStream in = Files.newInputStream( webXml ) ) {
            final DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature( XMLConstants.FEATURE_SECURE_PROCESSING, true );
            factory.setFeature( "http://apache.org/xml/features/disallow-doctype-decl", true );
            final Document doc = factory.newDocumentBuilder().parse( in );
            final NodeList nodes = doc.getElementsByTagName( "url-pattern" );
            final Set< String > patterns = new TreeSet<>();
            for ( int i = 0; i < nodes.getLength(); i++ ) {
                patterns.add( nodes.item( i ).getTextContent().trim() );
            }
            return patterns;
        } catch ( final ParserConfigurationException | SAXException e ) {
            throw new IOException( webXml + ": cannot parse web.xml: " + e.getMessage(), e );
        }
    }

    /** True for a pattern the API reference is responsible for. */
    public static boolean isApiPattern( final String pattern ) {
        for ( final String prefix : API_PREFIXES ) {
            if ( pattern.startsWith( prefix ) ) {
                return true;
            }
        }
        return false;
    }

    /**
     * The drift between web.xml and the catalogue, as a message that says which file to edit; empty when there is
     * none.
     *
     * @param webXmlPatterns  every url-pattern in web.xml
     * @param catalogued      the {@code pattern} of every catalogue endpoint
     * @param excluded        the {@code pattern} of every exclusions.json entry
     */
    public static String report( final Set< String > webXmlPatterns, final Set< String > catalogued,
                                 final Set< String > excluded ) {
        final Set< String > uncovered = new TreeSet<>();
        for ( final String pattern : webXmlPatterns ) {
            if ( isApiPattern( pattern ) && !catalogued.contains( pattern ) && !excluded.contains( pattern ) ) {
                uncovered.add( pattern );
            }
        }
        final Set< String > staleCatalogue = missingFrom( catalogued, webXmlPatterns );
        final Set< String > staleExclusions = missingFrom( excluded, webXmlPatterns );
        final StringBuilder out = new StringBuilder();
        if ( !uncovered.isEmpty() ) {
            out.append( "web.xml url-patterns with no catalogue entry and no exclusion: " ).append( uncovered )
                    .append( ". Add an endpoint with that \"pattern\" to a file in docs/api-reference/catalogue/,"
                            + " or list the pattern with a reason in docs/api-reference/exclusions.json.\n" );
        }
        if ( !staleCatalogue.isEmpty() ) {
            out.append( "catalogue \"pattern\" values that are not in web.xml: " ).append( staleCatalogue )
                    .append( ". Fix or remove those endpoints in docs/api-reference/catalogue/*.json.\n" );
        }
        if ( !staleExclusions.isEmpty() ) {
            out.append( "exclusions that are not in web.xml: " ).append( staleExclusions )
                    .append( ". Remove them from docs/api-reference/exclusions.json.\n" );
        }
        return out.toString();
    }

    private static Set< String > missingFrom( final Set< String > candidates, final Set< String > webXmlPatterns ) {
        final Set< String > missing = new TreeSet<>( candidates );
        missing.removeAll( webXmlPatterns );
        return missing;
    }
}
