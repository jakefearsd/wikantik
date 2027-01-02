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
package com.wikantik.auth.apikeys;

import com.wikantik.api.pagegraph.PageType;
import org.apache.commons.lang3.StringUtils;

import java.util.Arrays;
import java.util.stream.Collectors;

/** What the record of a program that brings an access token may say ({@link ApiKeyService#registerService}). */
public final class ServiceRules {

    private ServiceRules() {
    }

    /** Whether {@code pageType} is one a program can be limited to: a known type, spelled as frontmatter writes it. */
    public static boolean isPageType( final String pageType ) {
        final PageType type = PageType.fromFrontmatter( pageType );
        return type != PageType.UNKNOWN && type.asFrontmatterValue().equals( pageType );
    }

    /** Comma-separated page types a program can be limited to, for error messages. */
    public static String pageTypeNames() {
        return Arrays.stream( PageType.values() ).filter( t -> t != PageType.UNKNOWN ).map( PageType::asFrontmatterValue )
                .collect( Collectors.joining( ", " ) );
    }

    /** @throws IllegalArgumentException for a value the record cannot take */
    static void check( final ApiKeyService.ServiceIdentity caller, final String name, final String owner,
                       final ApiKeyService.Scope scope, final String pageType ) {
        if ( StringUtils.isAnyBlank( caller.issuer(), caller.subject(), name, owner ) ) {
            throw new IllegalArgumentException( "A calling program needs an issuer, a subject, a name and an owner" );
        }
        if ( scope != ApiKeyService.Scope.MCP_READ && scope != ApiKeyService.Scope.MCP_AGENT ) {
            throw new IllegalArgumentException( "A calling program may hold mcp_read or mcp_agent" );
        }
        if ( pageType != null && !isPageType( pageType ) ) {
            throw new IllegalArgumentException( "A calling program can be limited to one of " + pageTypeNames() );
        }
        if ( caller.issuer().length() > 300 || caller.subject().length() > 255 || name.length() > 200 ) {
            throw new IllegalArgumentException( "The issuer, the subject or the name of the program is too long" );
        }
    }
}
