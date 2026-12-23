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

import com.wikantik.api.core.Session;
import com.wikantik.auth.GroupPrincipal;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.io.Serial;
import java.security.Principal;
import java.util.List;
import java.util.stream.Stream;

/**
 * A signed-in reader as Spring Security sees one: the login name, {@code ROLE_} and the name for each of the wiki's
 * roles, {@code GROUP_} and the name for each wiki group. The two are apart because anybody who may create groups
 * could name one like a role.
 */
final class WikiAuthentication extends AbstractAuthenticationToken {

    @Serial
    private static final long serialVersionUID = 1L;

    private final Principal reader;

    WikiAuthentication( final Session session ) {
        super( authorities( session ) );
        this.reader = session.getLoginPrincipal();
        super.setAuthenticated( true );
    }

    private static List< GrantedAuthority > authorities( final Session session ) {
        return Stream.of( session.getRoles() ).< GrantedAuthority >map( role -> new SimpleGrantedAuthority(
                ( role instanceof GroupPrincipal ? "GROUP_" : "ROLE_" ) + role.getName() ) ).toList();
    }

    @Override
    public Principal getPrincipal() {
        return reader;
    }

    /** None: the wiki has checked them and does not keep them. */
    @Override
    public Object getCredentials() {
        return null;
    }
}
