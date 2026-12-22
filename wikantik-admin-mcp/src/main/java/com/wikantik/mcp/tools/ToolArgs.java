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
package com.wikantik.mcp.tools;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Map;

/** Lenient reading of tool arguments for the list tools, where a malformed optional value means "use the default". */
final class ToolArgs {

    private static final Logger LOG = LogManager.getLogger( ToolArgs.class );

    private ToolArgs() {
    }

    /**
     * The integer in {@code args[key]}: a number is truncated with {@link Number#intValue()}, a string is parsed
     * after stripping. An absent, null or unparseable (client-supplied) value yields {@code defaultValue}.
     */
    static int intArg( final Map< String, Object > args, final String key, final int defaultValue ) {
        final Object v = args.get( key );
        if ( v instanceof Number n ) {
            return n.intValue();
        }
        if ( v != null ) {
            try {
                return Integer.parseInt( v.toString().strip() );
            } catch ( final NumberFormatException e ) {
                LOG.debug( "Argument {}='{}' is not an integer; using default {}: {}", key, v, defaultValue, e.getMessage() );
            }
        }
        return defaultValue;
    }
}
