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
package com.wikantik.boot;

import com.wikantik.util.HttpUtil;
import jakarta.servlet.ServletException;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.RemoteIpValve;

import java.io.IOException;

/**
 * Takes the client's address and scheme from the proxy's headers, when it is the proxy that sends them. Tomcat's own
 * valve tells a proxy by a pattern on its address, and by default believes every private one; here the proxy is named.
 * A request that somebody else forwarded keeps its own address and is marked, so that it does not pass as internal.
 */
final class ProxyHeadersValve extends RemoteIpValve {

    private final NamedProxy proxy;

    ProxyHeadersValve( final NamedProxy proxy ) {
        this.proxy = proxy;
    }

    @Override
    public void invoke( final Request request, final Response response ) throws IOException, ServletException {
        if ( proxy.is( request.getRemoteAddr() ) ) {
            super.invoke( request, response );
        } else {
            if ( request.getHeader( getRemoteIpHeader() ) != null ) {
                request.setAttribute( HttpUtil.UNKNOWN_FORWARDER, true );
            }
            getNext().invoke( request, response );
        }
    }
}
