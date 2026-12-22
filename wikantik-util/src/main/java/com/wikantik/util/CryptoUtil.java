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

import at.favre.lib.crypto.bcrypt.BCrypt;
import at.favre.lib.crypto.bcrypt.LongPasswordStrategies;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Random;


/**
 * Hashes and verifies passwords. New and re-hashed passwords use bcrypt (prefix {@link #BCRYPT});
 * legacy salted SHA-256 ({@code {SHA-256}}) hashes remain verifiable (RFC 2307-compliant) so
 * existing accounts keep working and migrate transparently on next login. Salted SHA-1
 * ({@code {SSHA}}) is no longer supported: an {@code {SSHA}} entry is rejected.
 */
public final class CryptoUtil {

    /** No longer a supported hash algorithm — retained only so it can be recognized and rejected. */
    private static final String SSHA = "{SSHA}";

    private static final String SHA256 = "{SHA-256}";

    /**
     * Prefix marking a bcrypt hash; the value that follows is a standard {@code $2a$} bcrypt string.
     * This is the current default for new and re-hashed passwords.
     */
    public static final String BCRYPT = "{bcrypt}";

    /**
     * bcrypt work factor (~250 ms/hash on current hardware). Raise as hardware improves; existing
     * hashes carry their own cost in the encoded value, so a bump only affects newly-written hashes.
     * Overridable via the {@code com.wikantik.util.bcrypt.cost} system property (clamped to [4,31]) — a
     * TEST-ONLY knob: the unit suite performs thousands of logins against per-engine user stores,
     * and at cost 12 each hash/verify costs ~150-250 ms of pure key-stretching. Production must
     * never set it; any value below the default is warn-logged at class load.
     */
    private static final int DEFAULT_BCRYPT_COST = 12;

    private static final int BCRYPT_COST = resolveBcryptCost();

    private static int resolveBcryptCost() {
        final Integer override = Integer.getInteger( "com.wikantik.util.bcrypt.cost" );
        if( override == null ) {
            return DEFAULT_BCRYPT_COST;
        }
        final int cost = Math.max( 4, Math.min( 31, override ) );
        if( cost < DEFAULT_BCRYPT_COST ) {
            System.getLogger( CryptoUtil.class.getName() ).log( System.Logger.Level.WARNING,
                    "bcrypt cost lowered to {0} via com.wikantik.util.bcrypt.cost — acceptable ONLY in tests, never in production", cost );
        }
        return cost;
    }

    /** Long passwords (&gt; 72 bytes) are truncated — standard bcrypt behaviour — rather than rejected. */
    private static final BCrypt.Hasher BCRYPT_HASHER =
            BCrypt.with( BCrypt.Version.VERSION_2A, LongPasswordStrategies.truncate( BCrypt.Version.VERSION_2A ) );
    private static final BCrypt.Verifyer BCRYPT_VERIFYER =
            BCrypt.verifyer( BCrypt.Version.VERSION_2A, LongPasswordStrategies.truncate( BCrypt.Version.VERSION_2A ) );

    private static final Random RANDOM = new SecureRandom();

    private static final int DEFAULT_SALT_SIZE = 8;

    private static final String HELP = "--help";

    private static final String HASH = "--hash";

    private static final String VERIFY = "--verify";

    /**
     * Private constructor to prevent direct instantiation.
     */
    private CryptoUtil() {}

    /**
     * <p>
     * Convenience method for hashing and verifying salted SHA-256 passwords from
     * the command line. This method requires <code>commons-codec-1.3.jar</code>
     * (or a newer version) to be on the classpath. Command line arguments are
     * as follows:
     * </p>
     * <ul>
     * <li><code>--hash <var>password</var> SHA-256</code> - hashes <var>password</var></code>
     * and prints a password digest that looks like this: <blockquote><code>{SHA-256}yfT8SRT/WoOuNuA6KbJeF10OznZmb28=</code></blockquote></li>
     * <li><code>--verify <var>password</var> <var>digest</var></code> -
     * verifies <var>password</var> by extracting the salt from <var>digest</var>
     * (which is identical to what is printed by <code>--hash</code>) and
     * re-computing the digest again using the password and salt. If the
     * password supplied is the same as the one used to create the original
     * digest, <code>true</code> will be printed; otherwise <code>false</code></li>
     * </ul>
     * <p>For example, one way to use this utility is to change to JSPWiki's <code>build</code> directory
     * and type the following command:</p>
     * <blockquote><code>java -cp JSPWiki.jar:../lib/commons-codec-1.3.jar com.wikantik.util.CryptoUtil --hash mynewpassword</code></blockquote>
     * 
     * @param args arguments for this method as described above
     * @throws Exception Catches nothing; throws everything up.
     */
    @SuppressWarnings("PMD.SystemPrintln")
    public static void main( final String[] args ) throws Exception {
        // Print help if the user requested it, or if no arguments
        if( args.length == 0 || ( args.length == 1 && HELP.equals( args[0] ) ) ) {
            System.out.println( "Usage: CryptoUtil [options] " );
            System.out.println( "   --hash   password algorithm             create hash for password" );
            System.out.println( "   --verify password digest algorithm      verify password for digest" );
            System.out.println( "Valid algorithm options are {SHA-256}. If no algorithm is specified or an unsupported algorithm is specified, SHA-256 is used." );
            return;
        }

        if( HASH.equals( args[0] ) ) {
        // User wants to hash the password
            if( args.length < 2 ) {
                throw new IllegalArgumentException( "Error: --hash requires a 'password' argument." );
            }
            final String password = args[1].trim();
            final String algorithm = args.length > 2 ? args[2].trim() : SHA256;

            System.out.println( CryptoUtil.getSaltedPassword( password.getBytes( StandardCharsets.UTF_8 ), algorithm ) );
        } else if( VERIFY.equals( args[0] ) ) {
        // User wants to verify an existing password
            if( args.length < 3 ) {
                throw new IllegalArgumentException( "Error: --hash requires 'password' and 'digest' arguments." );
            }
            final String password = args[1].trim();
            final String digest = args[2].trim();

            System.out.println( CryptoUtil.verifySaltedPassword( password.getBytes( StandardCharsets.UTF_8 ), digest ) );
        } else {
            System.out.println( "Wrong usage. Try --help." );
        }
    }

    /**
     * <p>
     * Creates an RFC 2307-compliant salted, hashed password with the SHA-256
     * MessageDigest algorithm. After the password is digested, the first 32
     * bytes of the digest will be the actual password hash; the remaining bytes
     * will be a randomly generated salt of length {@link #DEFAULT_SALT_SIZE},
     * for example: <blockquote><code>{SHA-256}3cGWem65NCEkF5Ew5AEk45ak8LHUWAwPVXAyyw==</code></blockquote>
     * </p>
     * <p>
     * In layman's terms, the formula is
     * <code>digest( secret + salt ) + salt</code>. The resulting digest is Base64-encoded.
     * </p>
     * <p>
     * Note that successive invocations of this method with the same password
     * will result in different hashes! (This, of course, is exactly the point.)
     * </p>
     *
     * @param password the password to be digested
     * @param algorithm the algorithm marker, braces included ({@code {SHA-256}}); the name between the braces is
     *                  handed to {@link MessageDigest}
     * @return the Base64-encoded password hash, prepended by <code>{SHA-256}</code>.
     * @throws NoSuchAlgorithmException If your JVM does not supply the necessary algorithm. Should not happen.
     * @throws IllegalArgumentException if {@code algorithm} is {@code {SSHA}} — salted SHA-1 is no longer supported.
     */
    public static String getSaltedPassword( final byte[] password, final String algorithm ) throws NoSuchAlgorithmException {
        final byte[] salt = new byte[ DEFAULT_SALT_SIZE ];
        RANDOM.nextBytes( salt );

        return getSaltedPassword( password, salt, algorithm );
    }

    /**
     * <p>
     * Helper method that creates an RFC 2307-compliant salted, hashed password with the SHA-256
     * MessageDigest algorithm. After the password is digested, the first 32
     * bytes of the digest will be the actual password hash; the remaining bytes
     * will be the salt. Thus, supplying a password <code>testing123</code>
     * and a random salt <code>foo</code> produces a hash of the form:
     * </p>
     * <blockquote><code>{SHA-256}yfT8SRT/WoOuNuA6KbJeF10OznZmb28=</code></blockquote>
     * <p>
     * In layman's terms, the formula is
     * <code>digest( secret + salt ) + salt</code>. The resulting digest is Base64-encoded.</p>
     *
     * @param password the password to be digested
     * @param salt the random salt
     * @param algorithm the algorithm marker, braces included ({@code {SHA-256}})
     * @return the Base64-encoded password hash, prepended by <code>{SHA-256}</code>.
     * @throws NoSuchAlgorithmException If your JVM does not supply the necessary algorithm. Should not happen.
     * @throws IllegalArgumentException if {@code algorithm} is {@code {SSHA}} — salted SHA-1 is no longer supported.
     */
    static String getSaltedPassword( final byte[] password, final byte[] salt, final String algorithm ) throws NoSuchAlgorithmException {
        if( SSHA.equals( algorithm ) ) {
            throw new IllegalArgumentException( "{SSHA} (salted SHA-1) is no longer a supported hash algorithm; use {SHA-256}." );
        }
        final MessageDigest digest = MessageDigest.getInstance( algorithm.substring( 1, algorithm.length() - 1 ) );
        digest.update( password );
        final byte[] hash = digest.digest( salt );

        // Create an array with the hash plus the salt
        final byte[] all = new byte[hash.length + salt.length];
        System.arraycopy(hash, 0, all, 0, hash.length);
        System.arraycopy(salt, 0, all, hash.length, salt.length);
        final byte[] base64 = Base64.getEncoder().encode( all );
        
        return algorithm + new String( base64, StandardCharsets.UTF_8 );
    }

    /**
     * Hashes a password with bcrypt and returns it prefixed with {@link #BCRYPT}. This is the
     * current default for new and re-hashed (migrated) passwords, superseding salted SHA-256.
     *
     * @param password the raw password bytes (UTF-8)
     * @return the {@code {bcrypt}$2a$...} hash string
     */
    public static String getBcryptHash( final byte[] password ) {
        final char[] chars = new String( password, StandardCharsets.UTF_8 ).toCharArray();
        try {
            return BCRYPT + BCRYPT_HASHER.hashToString( BCRYPT_COST, chars );
        } finally {
            Arrays.fill( chars, '\0' );
        }
    }

    /**
     *  Compares a password to a given entry and returns true, if it matches. Handles bcrypt
     *  ({@link #BCRYPT}) as well as the legacy salted SHA-256 ({@code {SHA-256}}) format. An entry
     *  prefixed {@code {SSHA}} (salted SHA-1) is no longer supported and — like any entry not
     *  prefixed by a recognized algorithm marker — is rejected with {@link IllegalArgumentException}.
     *
     *  @param password The password in bytes.
     *  @param entry The password entry, prefixed with the algorithm marker.
     *  @return True, if the password matches.
     *  @throws NoSuchAlgorithmException If there is no SHA available.
     */
    public static boolean verifySaltedPassword( final byte[] password, final String entry ) throws NoSuchAlgorithmException {
        if( entry.startsWith( BCRYPT ) ) {
            final char[] chars = new String( password, StandardCharsets.UTF_8 ).toCharArray();
            try {
                return BCRYPT_VERIFYER.verify( chars, entry.substring( BCRYPT.length() ).toCharArray() ).verified;
            } finally {
                Arrays.fill( chars, '\0' );
            }
        }
        if( !entry.startsWith( SHA256 ) ) {
            throw new IllegalArgumentException( "Hash not prefixed by expected algorithm; is it really a salted hash?" );
        }
        final byte[] challenge = Base64.getDecoder().decode( entry.substring( SHA256.length() ).getBytes( StandardCharsets.UTF_8 ) );

        // Extract the password hash and salt
        final byte[] passwordHash = extractPasswordHash( challenge, 32 );
        final byte[] salt = extractSalt( challenge, 32 );

        // Re-create the hash using the password and the extracted salt
        final MessageDigest digest = MessageDigest.getInstance( SHA256.substring( 1, SHA256.length() - 1 ) );
        digest.update( password );
        final byte[] hash = digest.digest( salt );

        // See if our extracted hash matches what we just re-created
        return MessageDigest.isEqual( passwordHash, hash );
    }

    /**
     * Helper method that extracts the hashed password fragment from a supplied salted digest by taking the
     * first {@code hashLength} bytes.
     * 
     * @param digest the salted digest, which is assumed to have been previously decoded from Base64.
     * @param hashLength the length of the bare hash in bytes (32 for SHA-256)
     * @return the password hash
     * @throws IllegalArgumentException if the supplied digest is shorter than {@code hashLength}
     */
    static byte[] extractPasswordHash( final byte[] digest, final int hashLength ) throws IllegalArgumentException {
        if( digest.length < hashLength ) {
            throw new IllegalArgumentException( "Hash was shorter than expected; could not extract password hash!" );
        }

        // Extract the password hash
        final byte[] hash = new byte[ hashLength ];
        System.arraycopy( digest, 0, hash, 0, hashLength );

        return hash;
    }

    /**
     * Helper method that extracts the salt from supplied salted digest by taking all the characters after a given index.
     * 
     * @param digest the salted digest, which is assumed to have been previously decoded from Base64.
     * @param hashLength the length of the bare hash in bytes; the salt is everything after it
     * @return the salt
     * @throws IllegalArgumentException if the supplied digest is not longer than {@code hashLength} (no salt).
     */
    static byte[] extractSalt( final byte[] digest, final int hashLength ) throws IllegalArgumentException {
        if( digest.length <= hashLength ) {
            throw new IllegalArgumentException( "Hash was shorter than expected; we found no salt!" );
        }

        // Extract the salt
        final byte[] salt = new byte[digest.length - hashLength];
        System.arraycopy(digest, hashLength, salt, 0, digest.length - hashLength);

        return salt;
    }

}
