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

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An anonymous caller that asks for an HTML document gets the page shell for an admin address, and nothing else.
 * An address that the container decodes to {@code /admin/...} but that is not written that way (an encoded letter,
 * a doubled slash, a path parameter) once passed the admin check as "a browser navigation" and then reached the
 * admin controller, which answered with its JSON.
 */
public class AdminAddressVariantsIT {

    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    @ParameterizedTest
    @ValueSource( strings = { "/admin/apikeys", "/%61dmin/apikeys", "//admin/apikeys", "/admin;x=1/apikeys",
            "/%61dmin/audit", "/admin/apikeys;x=1", "/admin//apikeys", "/admin/%61pikeys" } )
    void anAnonymousBrowserRequestNeverGetsAdminData( final String address ) throws Exception {
        final HttpResponse< String > answer = CLIENT.send( HttpRequest.newBuilder(
                URI.create( ItHttp.baseUrl() + address ) ).header( "Accept", "text/html" ).GET().build(),
                HttpResponse.BodyHandlers.ofString() );
        final String type = answer.headers().firstValue( "Content-Type" ).orElse( "" );
        final boolean refused = answer.statusCode() >= 400;
        final boolean shell = answer.statusCode() == 200 && type.startsWith( "text/html" );
        assertTrue( refused || shell, address + " answered " + answer.statusCode() + " " + type );
        assertFalse( answer.body().contains( "\"keys\"" ) || answer.body().contains( "\"entries\"" ),
                address + " returned admin data" );
    }
}
