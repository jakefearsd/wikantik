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
package com.wikantik.its.rest;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The wiki serves its own fonts (SDS-32), also under a context path, which this module's wiki has. */
class FontsServedIT {

    private final HttpClient client = HttpClient.newHttpClient();
    private final URI base = URI.create( System.getProperty( "it-wikantik.base.url",
            "http://localhost:18080/wikantik-it-test-rest" ) + "/" );

    private HttpResponse< byte[] > get( final URI uri ) throws Exception {
        final HttpResponse< byte[] > answer = client.send( HttpRequest.newBuilder( uri ).build(), HttpResponse.BodyHandlers.ofByteArray() );
        assertEquals( 200, answer.statusCode(), uri.toString() );
        return answer;
    }

    private static String first( final String regex, final String text ) {
        final Matcher m = Pattern.compile( regex ).matcher( text );
        assertTrue( m.find(), regex + " in " + text.substring( 0, Math.min( 3000, text.length() ) ) );
        return m.group( 1 );
    }

    @Test
    void theShellsStyleSheetLeadsToAFontOfTheWiki() throws Exception {
        final String shell = new String( get( base ).body(), java.nio.charset.StandardCharsets.UTF_8 );
        assertFalse( shell.contains( "fonts.googleapis.com" ), "the shell asks Google for fonts" );
        final URI sheet = base.resolve( first( "<link[^>]+rel=\"stylesheet\"[^>]+href=\"([^\"]+)\"", shell ) );
        final String css = new String( get( sheet ).body(), java.nio.charset.StandardCharsets.UTF_8 );
        final HttpResponse< byte[] > font = get( sheet.resolve( first( "url\\((\\./dm-sans-latin-[^)]+\\.woff2)\\)", css ) ) );
        assertEquals( "wOF2", new String( font.body(), 0, 4, java.nio.charset.StandardCharsets.US_ASCII ) );
        assertTrue( font.headers().firstValue( "Cache-Control" ).orElse( "" ).contains( "immutable" ), font.headers().map().toString() );
    }
}
