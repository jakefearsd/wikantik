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
package com.wikantik;

import com.wikantik.api.exceptions.WikiException;
import com.wikantik.runtime.boot.BootStep;

import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/** A {@link TestEngine} whose datasource boot runs one extra step, inserted after a named step. */
public final class BootStepInjectingTestEngine extends TestEngine {

    private record Injection( String after, BootStep step ) { }

    /** Read during the superclass constructor, before this class's fields exist. */
    private static final ThreadLocal< Injection > PENDING = new ThreadLocal<>();

    private BootStepInjectingTestEngine( final Properties props ) throws WikiException {
        super( props );
    }

    /** Boots an engine whose datasource boot runs {@code step} right after the step named {@code after}. */
    public static TestEngine build( final Properties props, final String after, final BootStep step )
            throws WikiException {
        PENDING.set( new Injection( after, step ) );
        try {
            return new BootStepInjectingTestEngine( props );
        } finally {
            PENDING.remove();
        }
    }

    @Override
    List< BootStep > dataSourceBootSteps( final DataSourceBootProducts made ) {
        final List< BootStep > steps = super.dataSourceBootSteps( made );
        final Injection injection = PENDING.get();
        if ( injection == null ) {
            return steps;
        }
        final List< BootStep > out = new ArrayList<>( steps );
        for ( int i = 0; i < out.size(); i++ ) {
            if ( out.get( i ).name().equals( injection.after() ) ) {
                out.add( i + 1, injection.step() );
                return out;
            }
        }
        throw new IllegalArgumentException( "no boot step named " + injection.after() );
    }
}
