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
package com.wikantik.jdbc.guard;

import java.sql.SQLException;

/** A write refused because this container is not the active writer. SQLState 25006 (read-only transaction). */
public final class WriteRefusedException extends SQLException {

    private static final long serialVersionUID = 1L;

    /** The SQLState Postgres itself uses for a write in a read-only transaction. */
    public static final String SQL_STATE = "25006";

    public WriteRefusedException( final String what, final String guardState ) {
        super( "write refused (" + what + "): this container is not the active writer (" + guardState + ")",
               SQL_STATE );
    }
}
