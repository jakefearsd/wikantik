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
package com.wikantik.pages;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.wikantik.api.core.Page;

import java.io.Serializable;
import java.util.Comparator;
import java.util.Date;

/**
 *  Orders pages by lastModified date, most recent first. A page with no lastModified date sorts after every dated page.
 *  <p>
 *  If the dates are the same (or both missing), the order is that of {@link Page#compareTo}: page name, then version.
 *  A null argument compares as equal to anything.
 */
public class PageTimeComparator implements Comparator< Page >, Serializable {
	
    private static final long serialVersionUID = 0L;
    private static final Logger LOG = LogManager.getLogger( PageTimeComparator.class );

    /**
     *  {@inheritDoc}
     */
    @Override
    public int compare(final Page p1, final Page p2 ) {
        if( p1 == null || p2 == null ) {
            LOG.error( "W1 or W2 is NULL in PageTimeComparator!");
            return 0; // treated as equal so sorting does not fail on a null page
        }

        final Date w1LastMod = p1.getLastModified();
        final Date w2LastMod = p2.getLastModified();

        // A missing date sorts as the oldest (last), keeping the order total and transitive.
        if( w1LastMod == null || w2LastMod == null ) {
            if( w1LastMod == null && w2LastMod == null ) {
                LOG.debug( "NULL MODIFY DATE WITH {} and {}", p1.getName(), p2.getName() );
                return p1.compareTo( p2 );
            }
            LOG.debug( "NULL MODIFY DATE WITH {}", w1LastMod == null ? p1.getName() : p2.getName() );
            return w1LastMod == null ? 1 : -1;
        }

        // This gets most recent on top
        final int timecomparison = w2LastMod.compareTo( w1LastMod );
        if( timecomparison == 0 ) {
            return p1.compareTo( p2 );
        }

        return timecomparison;
    }

}
