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
package com.wikantik.attachment;

import java.io.Serial;

/**
 * An attachment write {@link AttachmentWriteService} refused: why ({@link #reason()}, which each surface maps to its
 * own status), the message for the caller, and a hint telling an agent what to do instead.
 */
public final class AttachmentRefusedException extends Exception {

    @Serial
    private static final long serialVersionUID = 1L;

    private final AttachmentWriteService.Reason reason;
    private final String hint;

    public AttachmentRefusedException( final AttachmentWriteService.Reason reason, final String message,
                                       final String hint ) {
        super( message );
        this.reason = reason;
        this.hint = hint;
    }

    public AttachmentWriteService.Reason reason() {
        return reason;
    }

    /** What the caller can do instead; may be null. */
    public String hint() {
        return hint;
    }
}
