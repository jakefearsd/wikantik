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
package com.wikantik.auth.user;

import java.io.Serializable;
import java.util.Date;
import java.util.Map;

/**
 * Builds the deep copy behind {@link DefaultUserProfile#copyOf(UserProfile)}.
 *
 * <p>Why it exists: copying reads every field of a foreign {@link UserProfile}; keeping that walk here leaves
 * {@link DefaultUserProfile} a plain serializable value holding only its own state. The invariant: the copy shares
 * no mutable object with its source (dates are re-created, the attributes map is duplicated), and the stored wiki
 * name survives even when it differs from the one the full name would derive.</p>
 */
final class UserProfileCopies {

    private UserProfileCopies() {
    }

    /**
     * Copies {@code src} into the fresh {@code target}, field by field, and returns {@code target}. A date is
     * copied into a new {@link Date}, so the target never shares one with the source; the attribute values are shared.
     */
    static DefaultUserProfile copyInto( final UserProfile src, final DefaultUserProfile target ) {
        target.setUid( src.getUid() );
        target.setLoginName( src.getLoginName() );
        // setFullname derives the wiki name; copy the stored one over it, because a shared
        // full name carries a numbered wiki name (JohnSmith2) that re-deriving would lose.
        target.setFullname( src.getFullname() );
        if ( src.getWikiName() != null && !src.getWikiName().isBlank() ) {
            target.setWikiName( src.getWikiName() );
        }
        target.setEmail( src.getEmail() );
        target.setPassword( src.getPassword() );
        target.setBio( src.getBio() );
        target.setCreated( src.getCreated() == null ? null : new Date( src.getCreated().getTime() ) );
        target.setLastModified( src.getLastModified() == null ? null : new Date( src.getLastModified().getTime() ) );
        target.setLastLogin( src.getLastLogin() == null ? null : new Date( src.getLastLogin().getTime() ) );
        target.setLockExpiry( src.getLockExpiry() == null ? null : new Date( src.getLockExpiry().getTime() ) );
        target.setPasswordMustChange( src.isPasswordMustChange() );
        final Map< String, Serializable > attrs = src.getAttributes();
        if ( attrs != null ) {
            target.getAttributes().putAll( attrs );
        }
        return target;
    }
}
