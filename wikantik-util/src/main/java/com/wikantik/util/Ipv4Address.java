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

package com.wikantik.util;

import org.apache.commons.lang3.StringUtils;

/**
 * Validation of IPv4 dotted-quad strings (no regex, no substring allocation) behind {@link HttpUtil#isIPV4Address}. Stateless.
 */
final class Ipv4Address {

    private static final int ZERO_CHAR = '0';
    private static final int NINE_CHAR = '9';
    private static final int DOT       = '.';

    private Ipv4Address() {
    }

    /**
     * Verifies whether a String represents an IPv4 address: four dot-separated decimal octets, each 0-255,
     * with nothing else in the string. Leading zeros are accepted ({@code 01.2.3.4}). Efficient: one pass, only a four-int
     * scratch array is allocated.
     *
     * @param name the address to test
     * @return the result
     */
    static boolean isIPV4Address( final String name ) {
        if( StringUtils.isEmpty( name ) || name.charAt( 0 ) == DOT || name.charAt( name.length() - 1 ) == DOT ) {
            return false;
        }

        final int[] addr = { 0, 0, 0, 0 };
        int currentOctet = 0;
        for( int i = 0; i < name.length(); i++ ) {
            if( currentOctet > 3 ) {
                return false;
            }
            final int ch = name.charAt( i );
            final boolean isDigit = ch >= ZERO_CHAR && ch <= NINE_CHAR;
            final boolean isDot = ch == DOT;
            if( !isDigit && !isDot ) {
                return false;
            }
            if( isDigit ) {
                addr[ currentOctet ] = 10 * addr[ currentOctet ] + ( ch - ZERO_CHAR );
                if( addr[ currentOctet ] > 255 ) {
                    return false;
                }
            } else if( name.charAt( i - 1 ) == DOT ) {
                return false;
            } else {
                currentOctet++;
            }
        }
        return currentOctet == 3;
    }

}
