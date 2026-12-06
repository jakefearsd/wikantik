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
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ScimPatchApplierTest {

    private JsonObject patch( String ops ) {
        return JsonParser.parseString(
            "{\"schemas\":[\"urn:ietf:params:scim:api:messages:2.0:PatchOp\"],\"Operations\":" + ops + "}"
        ).getAsJsonObject();
    }

    @Test
    void replaceActiveFalseIsDetected() {
        ScimPatchApplier.Result r = ScimPatchApplier.apply(
            patch( "[{\"op\":\"replace\",\"path\":\"active\",\"value\":false}]" ) );
        assertEquals( Boolean.FALSE, r.activeChange() );
    }

    @Test
    void replaceActiveTrueIsDetected() {
        ScimPatchApplier.Result r = ScimPatchApplier.apply(
            patch( "[{\"op\":\"replace\",\"path\":\"active\",\"value\":true}]" ) );
        assertEquals( Boolean.TRUE, r.activeChange() );
    }

    @Test
    void replaceWithoutPathButActiveInValueObject() {
        // Entra often sends {op:replace, value:{active:false}}
        ScimPatchApplier.Result r = ScimPatchApplier.apply(
            patch( "[{\"op\":\"replace\",\"value\":{\"active\":false}}]" ) );
        assertEquals( Boolean.FALSE, r.activeChange() );
    }

    @Test
    void complexValuePathRejected() {
        assertThrows( ScimPatchApplier.UnsupportedPatchException.class, () -> ScimPatchApplier.apply(
            patch( "[{\"op\":\"replace\",\"path\":\"emails[type eq \\\"work\\\"].value\",\"value\":\"x\"}]" ) ) );
    }

    private ScimPatchApplier.UnsupportedPatchException rejected( String ops ) {
        return assertThrows( ScimPatchApplier.UnsupportedPatchException.class,
            () -> ScimPatchApplier.apply( patch( ops ) ) );
    }

    @Test
    void missingOperationsArrayRejected() {
        final JsonObject bad = JsonParser.parseString( "{\"Operations\":5}" ).getAsJsonObject();
        final var ex = assertThrows( ScimPatchApplier.UnsupportedPatchException.class,
            () -> ScimPatchApplier.apply( bad ) );
        assertEquals( "invalidPath", ex.scimType() );
        assertEquals( "PatchOp missing Operations array", ex.getMessage() );
        assertThrows( ScimPatchApplier.UnsupportedPatchException.class,
            () -> ScimPatchApplier.apply( new JsonObject() ) );
    }

    @Test
    void dottedPathWithSpaceRejectedButPlainDottedAllowed() {
        final var ex = rejected( "[{\"op\":\"replace\",\"path\":\"name.given Name\",\"value\":\"x\"}]" );
        assertEquals( "Complex PATCH path not supported: name.given Name", ex.getMessage() );
        final var r = ScimPatchApplier.apply( patch( "[{\"op\":\"replace\",\"path\":\"name.givenName\",\"value\":\"x\"}]" ) );
        assertEquals( "x", r.attributes().get( "name.givenName" ).getAsString() );
    }

    @Test
    void unsupportedAndMissingOpRejected() {
        assertEquals( "Unsupported op: move", rejected( "[{\"op\":\"move\",\"path\":\"a\"}]" ).getMessage() );
        assertEquals( "Unsupported op: ", rejected( "[{\"path\":\"a\"}]" ).getMessage() );
    }

    @Test
    void opIsCaseInsensitive() {
        final var r = ScimPatchApplier.apply( patch( "[{\"op\":\"Add\",\"path\":\"title\",\"value\":\"t\"}]" ) );
        assertEquals( "t", r.attributes().get( "title" ).getAsString() );
        assertNull( r.activeChange() );
    }

    @Test
    void addActiveWithPathAndNullValueRejected() {
        final var ex = rejected( "[{\"op\":\"add\",\"path\":\"active\"}]" );
        assertEquals( "invalidValue", ex.scimType() );
        assertEquals( "'active' requires a value", ex.getMessage() );
        assertEquals( "invalidValue",
            rejected( "[{\"op\":\"replace\",\"path\":\"active\",\"value\":null}]" ).scimType() );
    }

    @Test
    void noPathValueObjectSplitsActiveFromOtherAttributes() {
        final var r = ScimPatchApplier.apply( patch(
            "[{\"op\":\"replace\",\"value\":{\"active\":true,\"displayName\":\"D\",\"externalId\":\"e\"}}]" ) );
        assertEquals( Boolean.TRUE, r.activeChange() );
        assertEquals( 2, r.attributes().size() );
        assertEquals( "D", r.attributes().get( "displayName" ).getAsString() );
        assertFalse( r.attributes().has( "active" ) );
        assertEquals( "invalidValue",
            rejected( "[{\"op\":\"add\",\"value\":{\"active\":null}}]" ).scimType() );
    }

    @Test
    void noPathWithNonObjectOrMissingValueIsIgnored() {
        final var r = ScimPatchApplier.apply( patch(
            "[{\"op\":\"replace\",\"value\":\"x\"},{\"op\":\"add\"}]" ) );
        assertNull( r.activeChange() );
        assertEquals( 0, r.attributes().size() );
    }

    @Test
    void removeRemovableProducesNull() {
        final var r = ScimPatchApplier.apply( patch(
            "[{\"op\":\"remove\",\"path\":\"emails\"},{\"op\":\"remove\",\"path\":\"externalId\"}]" ) );
        assertTrue( r.attributes().get( "emails" ).isJsonNull() );
        assertTrue( r.attributes().get( "externalId" ).isJsonNull() );
    }

    @Test
    void removeProtectedAndUnknownRejectedWithScimTypes() {
        final var prot = rejected( "[{\"op\":\"remove\",\"path\":\"userName\"}]" );
        assertEquals( "mutability", prot.scimType() );
        assertEquals( "Cannot remove 'userName'", prot.getMessage() );
        final var unk = rejected( "[{\"op\":\"remove\",\"path\":\"nickName\"}]" );
        assertEquals( "noTarget", unk.scimType() );
        assertEquals( "No such attribute to remove: nickName", unk.getMessage() );
    }

    @Test
    void removeWithoutPathIsIgnored() {
        final var r = ScimPatchApplier.apply( patch( "[{\"op\":\"remove\"}]" ) );
        assertEquals( 0, r.attributes().size() );
    }

    @Test
    void laterOperationsOverrideEarlier() {
        final var r = ScimPatchApplier.apply( patch(
            "[{\"op\":\"replace\",\"path\":\"active\",\"value\":false},"
            + "{\"op\":\"replace\",\"path\":\"active\",\"value\":true}]" ) );
        assertEquals( Boolean.TRUE, r.activeChange() );
    }
}
