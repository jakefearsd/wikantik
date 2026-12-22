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
package com.wikantik.filters;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.wikantik.api.core.Context;
import com.wikantik.api.filters.PageFilter;
import com.wikantik.util.TextUtil;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 *  This class is an example of how to have a simple filter.  It removes
 *  all nasty words located at <code>profanity.properties</code> file, inside 
 *  <code>org/apache/wiki/filters</code> package. The search of profanities
 *  is case unsensitive.
 *
 */
public class ProfanityFilter implements PageFilter {
	
    private static final Logger LOG = LogManager.getLogger( ProfanityFilter.class );
    
    private static final String PROPERTYFILE = "org/apache/wiki/filters/profanity.properties";

    /** Words to mask, loaded once; empty when the property file cannot be read. */
    private static final String[] PROFANITIES = loadProfanities();

    private static String[] loadProfanities() {
        final ClassLoader loader = ProfanityFilter.class.getClassLoader();
        try( InputStream in = loader.getResourceAsStream( PROPERTYFILE ) ) {
            if( in == null ) {
                throw new IOException( "No property file found! (Check the installation, it should be there.)" );
            }
            try( BufferedReader br =  new BufferedReader( new InputStreamReader( in, StandardCharsets.UTF_8 ) ) ) {

                // allow comments on profanities file
                return br.lines().filter(str -> !str.isEmpty() && !str.startsWith("#")).toArray(String[]::new);
            }
        } catch( final IOException e ) {
            LOG.error( "Unable to load profanities from {}", PROPERTYFILE, e );
        } catch( final Exception e ) {
            LOG.error( "Unable to initialize Profanity Filter", e );
        }
        return new String[0];
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public String preTranslate( final Context context, String content ) {
        for( final String word : PROFANITIES ) {
            final String replacement = word.charAt( 0 ) + "*" + word.charAt( word.length() - 1 );
            content = TextUtil.replaceStringCaseUnsensitive( content, word, replacement );
        }

        return content;
    }

}
