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
package com.wikantik.scim;

import com.google.gson.JsonObject;
import com.wikantik.api.core.Engine;
import com.wikantik.auth.ProfileNameRules;
import com.wikantik.auth.user.UserDatabase;
import com.wikantik.auth.user.UserProfile;
import com.wikantik.auth.sso.SSOAutoProvisionService;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Maps SCIM user attributes onto a {@link UserProfile}.
 *
 * <p>Pure field-mapping logic, deliberately kept off {@code ScimUserResource}: the servlet already
 * carries the HTTP surface for create/replace/patch/delete plus filtering and pagination, and folding
 * these branch-heavy mappers back into it pushes the class over the PMD {@code GodClass} and
 * {@code NPathComplexity} thresholds. Nothing here touches the servlet, the request, or the database —
 * only the profile and the parsed JSON — so it is also directly unit-testable without a servlet.</p>
 */
final class ScimUserFields {

    private ScimUserFields() {}

    /**
     * Applies the create/replace attributes shared by {@code POST /Users} and {@code PUT /Users/{id}}.
     * Each field is optional; a {@code null} leaves the existing profile value untouched.
     */
    static void applyCommonCreateFields( final UserProfile p, final ScimUserMapper.CreateFields f ) {
        if ( f.fullName() != null ) p.setFullname( f.fullName().trim() );
        if ( f.email() != null ) p.setEmail( f.email() );
        if ( f.displayName() != null ) p.setWikiName( f.displayName() );
        if ( f.externalId() != null ) {
            p.getAttributes().put( SSOAutoProvisionService.ATTR_SSO_SUBJECT, f.externalId() );
        }
    }

    /**
     * Applies the simple (non-{@code active}) attributes of a SCIM PATCH onto {@code p}.
     *
     * <p>Each attribute is applied independently — the {@code |=} accumulation is deliberate and must
     * NOT become {@code ||}, which would short-circuit and silently skip later attributes once one had
     * already changed.</p>
     *
     * @return {@code true} if any attribute was changed, i.e. the profile needs saving.
     */
    static boolean applyPatchAttributes( final UserProfile p, final JsonObject attrs ) {
        boolean dirty = false;
        dirty |= assign( stringOrNull( attrs, "displayName" ), p::setWikiName );
        dirty |= assign( stringOrNull( objectOrNull( attrs, "name" ), "formatted" ), v -> p.setFullname( v.trim() ) );
        dirty |= assign( firstEmail( attrs ), p::setEmail );
        dirty |= assign( stringOrNull( attrs, "externalId" ),
                v -> p.getAttributes().put( SSOAutoProvisionService.ATTR_SSO_SUBJECT, v ) );
        // A PATCH remove arrives as JSON null (ScimPatchApplier only lets removable attributes through).
        if ( isRemoved( attrs, "emails" ) && p.getEmail() != null ) {
            p.setEmail( null );
            dirty = true;
        }
        if ( isRemoved( attrs, "externalId" ) && p.getAttributes().remove( SSOAutoProvisionService.ATTR_SSO_SUBJECT ) != null ) {
            dirty = true;
        }
        return dirty;
    }

    /**
     * Reads every attribute of a PATCH the resource will use, so a wrong-shaped value is refused as a
     * {@link ScimBodyException} (SCIM 400) before anything is changed.
     */
    static void requireWellShaped( final JsonObject attrs ) {
        ScimBodyException.guard( () -> {
            proposedWiki( attrs );
            firstEmail( attrs );
            stringOrNull( attrs, "externalId" );
        } );
    }

    /**
     * Name check for a create or replace: a changed full name ({@code name.formatted}) must satisfy the display-name rules
     * and a changed wiki name ({@code displayName}) must not be reserved or be another account's login name. An unchanged
     * name is not re-checked, so an identity provider that re-sends the same name on every sync is never refused. Another
     * account may still share the <em>wiki</em> name; see {@link #keepWikiNameUnique}.
     *
     * @param current the existing profile, or {@code null} on create
     */
    static Optional< ProfileNameRules.NameViolation > createNameViolation( final Engine engine, final UserDatabase db,
            final String login, final UserProfile current, final ScimUserMapper.CreateFields f ) {
        return nameViolation( engine, db, login, current, f.fullName(), f.displayName() );
    }

    /** Name check for a PATCH; see {@link #createNameViolation}. */
    static Optional< ProfileNameRules.NameViolation > patchNameViolation( final Engine engine, final UserDatabase db,
            final UserProfile current, final JsonObject attrs ) {
        return nameViolation( engine, db, current.getLoginName(), current,
                stringOrNull( objectOrNull( attrs, "name" ), "formatted" ), stringOrNull( attrs, "displayName" ) );
    }

    private static Optional< ProfileNameRules.NameViolation > nameViolation( final Engine engine, final UserDatabase db,
            final String login, final UserProfile current, final String newFull, final String newDisplay ) {
        final String oldFull = current == null ? null : current.getFullname();
        final String oldWiki = current == null ? null : current.getWikiName();
        // Mirrors the profile: setting the full name derives the wiki name, and an explicit
        // displayName (applied after it) overrides that derived value.
        final String proposed = proposedWiki( newFull, newDisplay );
        final String proposedWiki = proposed != null ? proposed : oldWiki;
        final String proposedFull = newFull != null ? newFull : oldFull;
        return ProfileNameRules.nameChangeViolation( engine, db, login, oldFull, oldWiki, proposedFull, proposedWiki );
    }

    /**
     * On create, an absent or blank {@code name.formatted} gets the neutral {@code Member N} display name (never the
     * {@code userName}, which is usually an email), so no SCIM-provisioned account is left without one. Any supplied name
     * is returned untouched and validated by {@link #createNameViolation}.
     */
    static ScimUserMapper.CreateFields withProvisionedName( final Engine engine, final UserDatabase db, final String login,
            final ScimUserMapper.CreateFields f ) {
        if ( f.fullName() != null && !f.fullName().isBlank() ) {
            return f;
        }
        return new ScimUserMapper.CreateFields( f.userName(), f.externalId(),
                ProfileNameRules.availableDisplayName( engine, db, login, null ),
                f.email(), f.displayName(), f.active(), f.password() );
    }

    /**
     * A refused name: a collision with another account (login or display name) is SCIM {@code uniqueness} (409); a
     * malformed or reserved one is {@code invalidValue} (400).
     */
    static void sendNameViolation( final HttpServletResponse resp, final ProfileNameRules.NameViolation violation )
            throws IOException {
        if ( violation.isConflict() ) {
            AbstractScimServlet.sendError( resp, 409, "uniqueness", violation.message() );
        } else {
            AbstractScimServlet.sendError( resp, 400, "invalidValue", violation.message() );
        }
    }

    /**
     * The wiki name a write sets: an explicit {@code displayName} wins over the one derived from the
     * full name; {@code null} when the write sets neither.
     */
    static String proposedWiki( final String newFull, final String newDisplay ) {
        return newDisplay != null ? newDisplay : ProfileNameRules.derivedWikiName( newFull );
    }

    /** {@link #proposedWiki} for a PATCH's attributes. */
    static String proposedWiki( final JsonObject attrs ) {
        return proposedWiki( stringOrNull( objectOrNull( attrs, "name" ), "formatted" ), stringOrNull( attrs, "displayName" ) );
    }

    /**
     * Run after the names are applied: wiki names are unique, so when another account already holds
     * {@code proposedWiki} the profile gets a numbered one ({@link ProfileNameRules#availableWikiName}).
     * A stored numbered wiki name is kept, so an identity provider re-sending the same name does not
     * churn it.
     *
     * @param previousWiki the wiki name before this write, or {@code null} on create
     */
    static void keepWikiNameUnique( final Engine engine, final UserDatabase db, final String login, final UserProfile p,
            final String previousWiki, final String proposedWiki ) {
        if ( proposedWiki == null ) {
            return;
        }
        final String wiki = ProfileNameRules.availableWikiName( engine, db, login, proposedWiki, previousWiki );
        if ( !proposedWiki.equals( wiki ) ) {
            p.setWikiName( wiki );
        }
    }

    /** Applies {@code value} via {@code setter} when non-null; reports whether it did. */
    private static boolean assign( final String value, final Consumer< String > setter ) {
        if ( value == null ) return false;
        setter.accept( value );
        return true;
    }

    private static boolean isRemoved( final JsonObject attrs, final String key ) {
        return attrs.has( key ) && attrs.get( key ).isJsonNull();
    }

    /** {@code o.key} as a string, or null when absent, JSON-null, or {@code o} itself is null. */
    private static String stringOrNull( final JsonObject o, final String key ) {
        if ( o == null || !o.has( key ) || o.get( key ).isJsonNull() ) return null;
        return o.get( key ).getAsString();
    }

    /** {@code o.key} as an object, or null when absent or not an object. */
    private static JsonObject objectOrNull( final JsonObject o, final String key ) {
        return o.has( key ) && o.get( key ).isJsonObject() ? o.getAsJsonObject( key ) : null;
    }

    /** The {@code value} of the first entry of the {@code emails} array, or null. */
    private static String firstEmail( final JsonObject attrs ) {
        if ( !attrs.has( "emails" ) || !attrs.get( "emails" ).isJsonArray() ) return null;
        final var arr = attrs.getAsJsonArray( "emails" );
        if ( arr.isEmpty() ) return null;
        return stringOrNull( arr.get( 0 ).getAsJsonObject(), "value" );
    }
}
