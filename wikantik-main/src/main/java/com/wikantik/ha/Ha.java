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
package com.wikantik.ha;

import com.wikantik.jdbc.guard.WriteGuards;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Gates for code that must only run on the active container. Both are always true in single mode and are
 * passed as {@code BooleanSupplier} method references to code outside wikantik-main.
 */
public final class Ha {

    private static final Logger LOG = LogManager.getLogger( Ha.class );

    private Ha() {
    }

    /** True once promotion has started the active-only jobs, false from the start of a drain. */
    public static boolean isActive() {
        return HaRuntime.current().activeJobsAllowed();
    }

    /** True once the write guard is open (promotion opens it before the deferred writes run). */
    public static boolean mayWrite() {
        return WriteGuards.current().isOpen();
    }

    /**
     * For a boot-time one-shot that writes shared state: on a container that is not active (a lease-mode standby)
     * registers {@code task} as the promotion task {@code name} and returns true; on an active container (always, in
     * single mode) registers nothing and returns false, and the caller runs its one-shot as before. {@code task} must
     * call the underlying operation, never the code that called this, so it cannot defer itself again.
     */
    public static boolean deferToPromotion( final String name, final Runnable task ) {
        if ( isActive() ) {
            return false;
        }
        HaRuntime.current().promotionTasks().register( name, task );
        LOG.info( "Boot write '{}' deferred to promotion: this container is not active", name );
        return true;
    }
}
