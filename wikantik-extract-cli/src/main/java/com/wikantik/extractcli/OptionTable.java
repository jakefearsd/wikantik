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
package com.wikantik.extractcli;

import java.util.HashMap;
import java.util.Map;
import java.util.function.BiConsumer;

/**
 * A flag-to-action table shared by the CLIs' {@code Args.parse}. Each flag is a small command
 * that mutates the argument bag, so adding a flag is one registration instead of one more
 * {@code switch} arm (which is what pushed both parsers past the complexity threshold).
 *
 * <p>Error text is part of the CLIs' observable contract (tests and users match on it):
 * {@code "unknown argument: <flag>"} and {@code "<flag> requires a value"}. Do not reword.</p>
 *
 * @param <T> the mutable argument bag the flags write into
 */
final class OptionTable< T > {

    private record Option< T >( boolean takesValue, BiConsumer< T, String > action ) { }

    private final Map< String, Option< T > > options = new HashMap<>();

    /** Registers a flag that consumes the following argv element as its value. */
    OptionTable< T > value( final String flag, final BiConsumer< T, String > action ) {
        options.put( flag, new Option<>( true, action ) );
        return this;
    }

    /** Registers a flag that takes no value; the action receives {@code null}. */
    OptionTable< T > flag( final String flag, final java.util.function.Consumer< T > action ) {
        options.put( flag, new Option<>( false, ( t, v ) -> action.accept( t ) ) );
        return this;
    }

    /**
     * Applies every argument in order. A value-taking flag at the very end of argv fails with
     * "requires a value"; an unregistered token fails with "unknown argument". Flags apply as they
     * are read, so an earlier flag's side effect happens before a later argument's failure.
     */
    void apply( final String[] argv, final T target ) {
        for ( int i = 0; i < argv.length; i++ ) {
            final String key = argv[ i ];
            final Option< T > option = options.get( key );
            if ( option == null ) {
                throw new IllegalArgumentException( "unknown argument: " + key );
            }
            if ( option.takesValue() ) {
                i++;
                if ( i >= argv.length ) {
                    throw new IllegalArgumentException( key + " requires a value" );
                }
                option.action().accept( target, argv[ i ] );
            } else {
                option.action().accept( target, null );
            }
        }
    }
}
