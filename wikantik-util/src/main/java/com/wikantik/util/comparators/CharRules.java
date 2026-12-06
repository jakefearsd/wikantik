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

package com.wikantik.util.comparators;

import com.wikantik.util.comparators.HumanComparator.CharType;

/**
 * Character-level rules for {@link HumanComparator}: character classification, deferred case
 * tie-breaking and numeric run comparison. Stateless; kept apart so the comparator itself only
 * holds the ordering algorithm and the configurable sort order.
 */
final class CharRules {

    private CharRules() {
    }

    /**
     * Notes the first case-only difference encountered between two otherwise
     * equal characters, deferring it as the final tie-breaker (see
     * {@link HumanComparator#compare(String, String)}).
     */
    static int updateCaseComparison( final int caseComparison, final char c1, final char c2,
                                       final char lc1, final char lc2 )
    {
        if( caseComparison == 0 && c1 != c2 && lc1 == lc2 )
        {
            if( Character.isLowerCase( c1 ) )
                return 1;
            else if( Character.isLowerCase( c2 ) )
                return -1;
        }
        return caseComparison;
    }

    /**
     * Advances {@code idx} while {@code chars[idx]} is a digit and {@code idx < limit}.
     */
    static int skipDigits( final char[] chars, final int idx, final int limit )
    {
        int newIdx = idx;
        while ( newIdx < limit && Character.isDigit( chars[newIdx] ) ) {
            newIdx++;
        }
        return newIdx;
    }

    /**
     * Do a numeric comparison on two otherwise identical char arrays.
     * 
     * @param left the left hand character array.
     * @param offset the index of the first digit of the number in both char
     *            arrays.
     * @return negative, zero or positive depending on the numeric comparison of
     *         left and right.
     */
    static int compareDigits(final char[] left, final char[] right, final int offset )
    {
        // Calculate the integer value of the left hand side
        int idx = offset;
        while ( idx < left.length && Character.isDigit( left[idx] ) ) {
        	idx++;
        }
        final int leftLen = idx - offset;
        final int leftValue = Integer.parseInt( new String( left, offset, leftLen ) );

        // Calculate the integer value of the right hand side
        idx = offset;
        while ( idx < right.length && Character.isDigit( right[idx] ) ) {
        	idx++;
        }
        final int rightLen = idx - offset;
        final int rightValue = Integer.parseInt( new String( right, offset, rightLen ) );

        if( leftValue == rightValue ) {
            return leftLen - rightLen; // Same value so use the lengths
        }
        return leftValue - rightValue; // Otherwise compare the values
    }

    /**
     * Very broadly characterises a character as a digit, a letter or a punctuation character.
     * 
     * @param c <code>char</code> to be characterised
     * @return <code>IS_DIGIT</code> if it's a digit, <code>IS_LETTER</code> if
     *         it's a letter, <code>IS_PUNC</code> otherwise.
     */
    static CharType mapCharTypes(final char c ) {
        if( Character.isDigit( c ) ) {
            return CharType.TYPE_DIGIT;
        } else if( Character.isLetter( c ) ) {
            return CharType.TYPE_LETTER;
        } else {
            return CharType.TYPE_OTHER;
        }
    }

}
