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
package com.wikantik.auth;

import com.wikantik.api.core.Engine;
import com.wikantik.api.managers.PageManager;
import com.wikantik.auth.acl.AclManager;
import com.wikantik.auth.authorize.GroupManager;
import com.wikantik.auth.subsystem.AuthSubsystemBridge;
import com.wikantik.page.subsystem.PageSubsystemBridge;

/**
 * The engine and the managers {@link DefaultAuthorizationManager} and its collaborators consult, resolved lazily.
 *
 * <p>Why it exists: in the production SPI path the authorization manager is initialized before the page, ACL, group
 * and user managers, so each is looked up on first use and cached; the unit-test constructor supplies them eagerly
 * and the engine is then never consulted for them. One holder serves the manager, its decision logic and its
 * private-cluster rule, so all of them see the same instances. Like the fields it replaced, the cache is not
 * synchronized: a racing first use resolves the same engine-owned manager twice, harmlessly.</p>
 */
final class ManagerLookup {

    private Engine engine;
    private PageManager pageManager;
    private AclManager aclManager;
    private GroupManager groupManager;
    private UserManager userManager;

    /** An empty lookup, bound to its engine by {@link #bind(Engine)} at initialization. */
    ManagerLookup() {
    }

    /** A lookup with every manager supplied up front (unit tests). */
    ManagerLookup( final Engine engine, final PageManager pageManager, final AclManager aclManager,
                   final GroupManager groupManager, final UserManager userManager ) {
        this.engine = engine;
        this.pageManager = pageManager;
        this.aclManager = aclManager;
        this.groupManager = groupManager;
        this.userManager = userManager;
    }

    /** Sets the engine the managers are resolved from. */
    void bind( final Engine engine ) {
        this.engine = engine;
    }

    Engine engine() {
        return engine;
    }

    PageManager pageManager() {
        if ( pageManager == null ) {
            pageManager = PageSubsystemBridge.fromLegacyEngine( engine ).pages();
        }
        return pageManager;
    }

    AclManager aclManager() {
        if ( aclManager == null ) {
            aclManager = AuthSubsystemBridge.fromLegacyEngine( engine ).aclManager();
        }
        return aclManager;
    }

    GroupManager groupManager() {
        if ( groupManager == null ) {
            groupManager = AuthSubsystemBridge.fromLegacyEngine( engine ).groups();
        }
        return groupManager;
    }

    UserManager userManager() {
        if ( userManager == null ) {
            userManager = AuthSubsystemBridge.fromLegacyEngine( engine ).users();
        }
        return userManager;
    }
}
