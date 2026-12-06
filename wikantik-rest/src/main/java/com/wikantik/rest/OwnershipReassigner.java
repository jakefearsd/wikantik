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
package com.wikantik.rest;

import com.google.gson.JsonArray;
import com.wikantik.comments.PageOwnerService;

/**
 * The write side of {@link AdminPageOwnershipResource}: applies an already-validated reassignment
 * to the {@link PageOwnerService}. Holds no state beyond the service it delegates to.
 */
final class OwnershipReassigner {

    private final PageOwnerService pageOwners;

    OwnershipReassigner( final PageOwnerService pageOwners ) {
        this.pageOwners = pageOwners;
    }

    /** Sets {@code storedOwner} (null orphans) on every page id in the array, in order; returns the count. */
    int reassignPages( final JsonArray pages, final String storedOwner, final String assignedBy ) {
        int updated = 0;
        for ( int i = 0; i < pages.size(); i++ ) {
            final String cid = pages.get( i ).getAsString();
            pageOwners.setOwner( cid, storedOwner, assignedBy );
            updated++;
        }
        return updated;
    }

    /**
     * Bulk move between owners; {@link AdminPageOwnershipResource#ORPHANED} on either side means the
     * NULL owner. Orphaned-to-orphaned is a no-op returning 0.
     */
    int reassignByUser( final String fromOwner, final String toOwner, final String assignedBy ) {
        final boolean fromOrphaned = AdminPageOwnershipResource.ORPHANED.equals( fromOwner );
        final boolean toOrphaned = AdminPageOwnershipResource.ORPHANED.equals( toOwner );
        if ( fromOrphaned && toOrphaned ) {
            return 0;
        }
        if ( fromOrphaned ) {
            return pageOwners.reassignFromOrphaned( toOwner, assignedBy );
        }
        if ( toOrphaned ) {
            return pageOwners.orphanByOwner( fromOwner, assignedBy );
        }
        return pageOwners.bulkReassign( fromOwner, toOwner, assignedBy );
    }
}
