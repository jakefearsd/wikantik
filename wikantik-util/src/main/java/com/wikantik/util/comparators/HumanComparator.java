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

import java.util.Comparator;
import java.util.Objects;

/**
 * A comparator that sorts Strings using "human" ordering, including decimal
 * ordering. Only works for languages where every character is lexicographically
 * distinct and correctly unicode ordered (e.g. English); for other languages use a {@link LocaleComparator}.
 * Pretty efficient but still slower than String.compareTo().
 *
 * <p>Runs of digits compare by numeric value (so {@code a2} sorts before {@code a10}); a run too long for an
 * {@code int} is not supported. Letters compare case-insensitively, with a case-only difference deferred as the
 * final tie-breaker (a lower-case letter sorts after the upper-case one). {@code null} sorts before any string.
 * Instances are not thread-safe against a concurrent {@link #setSortOrder}; the shared default instance cannot
 * be reconfigured.
 */
public final class HumanComparator implements Comparator< String > {

    // Constants for categorising characters and specifying category level
    // ordering
    public enum CharType
    {
        TYPE_OTHER, TYPE_DIGIT, TYPE_LETTER
    }

    // A special singleton instance for quick access
    public static final Comparator<String> DEFAULT_HUMAN_COMPARATOR = new HumanComparator();

    /**
     * Returns a singleton comparator that implements the default behaviour.
     * 
     * @return the singleton comparator.
     */
    public static Comparator<String> getInstance()
    {
        return DEFAULT_HUMAN_COMPARATOR;
    }

    private CharType[] sortOrder = { CharType.TYPE_OTHER, CharType.TYPE_DIGIT, CharType.TYPE_LETTER };

    /**
     * Default constructor which does nothing. Here because it has a non-default
     * constructor.
     */
    public HumanComparator()
    {
        // Empty
    }

    /**
     * Constructor specifying all the character type order.
     * 
     * @param sortOrder see setSortOrder
     */
    public HumanComparator(final CharType[] sortOrder )
    {
        setSortOrder( sortOrder );
    }

    /*
     * (non-Javadoc)
     * @see java.util.Comparator#compare(java.lang.Object, java.lang.Object)
     */
    @Override
    public int compare(final String str1, final String str2 )
    {
        // Some quick and easy checks
        if( Objects.equals( str1, str2 ) ) {
            // they're identical, possibly both null
            return 0;
        } else if ( str1 == null ) {
            // str1 is null and str2 isn't so str1 is smaller
            return -1;
        } else if ( str2 == null ) {
            // str2 is null and str1 isn't so str1 is bigger
            return 1;
        }

        final char[] s1 = str1.toCharArray();
        final char[] s2 = str2.toCharArray();
        final int len1 = s1.length;
        final int len2 = s2.length;
        int idx = 0;
        // caseComparison used to defer a case sensitive comparison
        int caseComparison = 0;

        while ( idx < len1 && idx < len2 )
        {
            char c1 = s1[idx];
            char c2 = s2[idx++];

            // Convert to lower case
            final char lc1 = Character.toLowerCase( c1 );
            final char lc2 = Character.toLowerCase( c2 );

            // If case makes a difference, note the difference the first time
            // it's encountered
            caseComparison = CharRules.updateCaseComparison( caseComparison, c1, c2, lc1, lc2 );
            // Do the rest of the tests in lower case
            c1 = lc1;
            c2 = lc2;

            // leading zeros are a special case
            if( c1 != c2 || c1 == '0' )
            {
                final CharCompareOutcome outcome = compareAt( s1, s2, len1, len2, idx, c1, c2 );
                if( outcome.result() != null )
                {
                    return outcome.result();
                }
                // No terminal result yet — outcome.idx() has spun past the digits already tried
                idx = outcome.idx();
            }
        }

        if( len1 == len2 )
        {
            // identical so return any case dependency
            return caseComparison;
        }

        // Shorter String is less
        return len1 - len2;
    }

    /** Terminal comparison result (non-null) and the updated scan index. */
    private record CharCompareOutcome( Integer result, int idx ) { }

    /**
     * Compares two (already lower-cased) differing characters at {@code idx}
     * (the index just past both characters in their respective arrays).
     * Returns a terminal comparison result, or a null result with the index
     * advanced past a run of matching digits when both characters are digits
     * that compare equal and comparison must continue.
     */
    private CharCompareOutcome compareAt( final char[] s1, final char[] s2, final int len1, final int len2,
                                           final int idx, final char c1, final char c2 )
    {
        // They might be different, now we can do a comparison
        final CharType type1 = CharRules.mapCharTypes( c1 );
        final CharType type2 = CharRules.mapCharTypes( c2 );

        // Do the character class check
        int result = compareCharTypes( type1, type2 );
        if( result != 0 )
        {
            // different character classes so that's sufficient
            return new CharCompareOutcome( result, idx );
        }

        // If they're not digits, use character to character comparison
        if( type1 != CharType.TYPE_DIGIT )
        {
            final Character ch1 = c1;
            final Character ch2 = c2;
            return new CharCompareOutcome( ch1.compareTo( ch2 ), idx );
        }

        // The only way to get here is both characters are digits
        assert( type1 == CharType.TYPE_DIGIT && type2 == CharType.TYPE_DIGIT );
        result = CharRules.compareDigits( s1, s2, idx - 1 );
        if( result != 0 )
        {
            // Got a result so return it
            return new CharCompareOutcome( result, idx );
        }

        // No result yet, spin through the digits and continue trying
        return new CharCompareOutcome( null, CharRules.skipDigits( s1, idx, Math.min( len1, len2 ) ) );
    }

    /**
     * Implements ordering based on broad categories, in the configured {@link #setSortOrder sort order}
     * (by default other characters, then digits, then letters)
     * 
     * @param type1 first CharType
     * @param type2 second CharType
     * @return -1 if type1 < type2, 0 if type1 == type2, 1 if type1 > type2
     */
    private int compareCharTypes(final CharType type1, final CharType type2 )
    {
        if( type1 == type2 )
        {
            // Same type so equal
            return 0;
        } else if( type1 == sortOrder[0] )
        {
            // t1 is the lowest order and t2 isn't so t1 must be less
            return -1;
        } else if( type2 == sortOrder[0] )
        {
            // t2 is the lowest order and t1 isn't so t1 must be more
            return 1;
        } else if( type1 == sortOrder[1] )
        {
            // t1 is the middle order and t2 isn't so t1 must be less
            return -1;
        } else if( type2 == sortOrder[1] )
        {
            // t2 is the middle order and t1 isn't so t1 must be more
            return 1;
        } else
        {
            // Can't possibly get here as that would mean they're both sortOrder[2]
            assert( type1 != type2 );
            return 0;
        }
    }

    /**
     * Set the order in which letters, numbers and everything else is presented.
     * Default is other, digits and then letters. For example, the strings
     * "abb", "a1b" and "a b" will sort in the order "a b", "a1b" then "abb" by
     * default.
     * 
     * @param sortOrder Must be an array of <code>CharType</code> containing
     *            exactly 3 elements each of which must be distinct.
     * @throws IllegalArgumentException if being called on the result of
     *             {@link #getInstance()} or
     *             <code>sortOrder</code> is not exactly 3 different
     *             <code>CharType</code>.
     */
    public void setSortOrder(final CharType[] sortOrder ) {
        if( this == DEFAULT_HUMAN_COMPARATOR ) {
        	throw new IllegalArgumentException( "Can't call setters on default " + HumanComparator.class.getName() );
        }

        // Sanity check the sort order
        if( sortOrder == null || sortOrder.length != 3 ) {
            throw new IllegalArgumentException( "There must be exactly three elements in the sort order" );
        }
        if( sortOrder[0] == sortOrder[1] || sortOrder[0] == sortOrder[2] || sortOrder[1] == sortOrder[2] ) {
            throw new IllegalArgumentException( "The sort order must contain EXACTLY one of each CharType" );
        }
        this.sortOrder = sortOrder.clone();
    }

}
