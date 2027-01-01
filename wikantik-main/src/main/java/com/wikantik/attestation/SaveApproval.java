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
package com.wikantik.attestation;

import com.wikantik.api.frontmatter.FrontmatterParser;
import com.wikantik.api.frontmatter.schema.FieldViolation;
import com.wikantik.api.frontmatter.schema.Severity;

import java.util.List;
import java.util.Map;

/**
 * What the answer to a save says about the page's design approval: the {@code approval} object as it stands after the
 * save (DPA-51), and a warning for each approval field the saved frontmatter carries (DPA-53). A page without an
 * attestation gets neither.
 *
 * @param approval the object of {@link ApprovalViews#forSlug}, or null when no approval counts
 * @param warnings to list with the save's frontmatter warnings
 */
public record SaveApproval( Map< String, Object > approval, List< FieldViolation > warnings ) {

    /** Nothing to say. */
    public static final SaveApproval NONE = new SaveApproval( null, List.of() );

    /** Frontmatter fields that look like a record of an approval and are none. */
    private static final List< String > APPROVAL_FIELDS =
            List.of( "approved_version", "approved_by", "approved_at", "approved_how" );

    /**
     * Call after the save. The caller may edit the page, so the object names the approver. No state is given for a
     * page whose approvals are all withdrawn, nor when the state is not known for the stored text
     * ({@link ApprovalViews#afterSave}).
     *
     * @param views      null while the feature is off: then nothing is read
     * @param storedText the page's text as it was stored
     */
    public static SaveApproval of( final ApprovalViews views, final String slug, final String storedText ) {
        if ( views == null || storedText == null ) {
            return NONE;
        }
        return views.afterSave( slug, storedText )
                .map( found -> new SaveApproval(
                        found.isEmpty() || ApprovalState.DRAFT.wire().equals( found.get( "state" ) ) ? null : found,
                        fieldWarnings( storedText ) ) )
                .orElse( NONE );
    }

    private static List< FieldViolation > fieldWarnings( final String storedText ) {
        final Map< String, Object > frontmatter = FrontmatterParser.parse( storedText ).metadata();
        return APPROVAL_FIELDS.stream().filter( frontmatter::containsKey )
                .map( field -> FieldViolation.of( field, Severity.WARNING, "approval.field",
                        "'" + field + "' in the frontmatter does not record an approval. The page's approval is shown "
                                + "on the page's banner and in the `approval` object of its answers, not in frontmatter." ) )
                .toList();
    }
}
