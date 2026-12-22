package com.wikantik.util.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses a Wikantik defaults file ({@code ini/wikantik.properties},
 * {@code wikantik-mcp.properties}) into structured entries. The comment block
 * immediately above a key (no blank line in between) is that key's
 * documentation: free description lines plus the directives {@code Type:},
 * {@code Blank means:} and {@code Source:}. A {@code # [Section]} line opens a
 * section.
 *
 * <p>Directives are written last in the block, immediately before the key.
 * A comment line that follows a directive, is non-empty, and does not itself
 * match a directive pattern is treated as that directive's continuation and
 * joined onto it with a single space — this is how a multi-line
 * {@code Blank means:} explanation is written. A description line must
 * therefore <em>precede</em> the directive block; once the first directive is
 * seen, every following non-directive line belongs to that directive, never
 * to the description.</p>
 *
 * See docs/superpowers/specs/2026-09-05-configuration-surface-design.md.
 */
public final class ConfigReference {

    private static final Pattern SECTION = Pattern.compile( "^#\\s*\\[(.+?)\\]\\s*$" );
    private static final Pattern KEY_VALUE = Pattern.compile( "^([A-Za-z0-9_.\\-]+)\\s*[=:]\\s*(.*)$" );
    private static final Pattern COMMENTED_KEY = Pattern.compile( "^[#!]\\s*([A-Za-z0-9_.\\-]+)\\s*[=:].*$" );
    private static final Pattern DIRECTIVE = Pattern.compile( "^(Type|Blank means|Source):\\s*(.*)$" );

    private ConfigReference() {}

    /**
     * One declared key. {@code type} and {@code blankMeans} are {@code null} when the directive is absent,
     * {@code source} defaults to {@code "properties"}, {@code section} is {@code null} before the first section
     * line, and {@code line} is 1-based.
     */
    public record Entry( String key, String value, List<String> description, String type,
                         String blankMeans, String source, String section, int line ) {
        public boolean isBlank() { return value.isBlank(); }
        public boolean hasType() { return type != null && !type.isBlank(); }
        public boolean hasDescription() { return !description.isEmpty(); }
        public String envOverrideName() { return key.replace( '.', '_' ); }
    }

    public record Parsed( List<Entry> entries, List<String> commentedOutKeys, List<String> duplicateKeys ) {
        public Optional<Entry> entry( final String key ) {
            return entries.stream().filter( e -> e.key().equals( key ) ).findFirst();
        }
        public Set<String> keys() {
            final Set<String> keys = new LinkedHashSet<>();
            entries.forEach( e -> keys.add( e.key() ) );
            return keys;
        }
    }

    /** Parses a properties file, read as ISO-8859-1 (the encoding of {@code java.util.Properties} files). */
    public static Parsed parse( final Path file, final String keyPrefix ) throws IOException {
        return parse( Files.readAllLines( file, StandardCharsets.ISO_8859_1 ), keyPrefix );
    }

    /**
     * Parses properties lines. Only keys starting with {@code keyPrefix} become entries (or
     * {@linkplain Parsed#commentedOutKeys() commented-out keys}); a key declared twice is listed once in
     * {@link Parsed#duplicateKeys()} and both declarations stay in {@link Parsed#entries()}. The result is immutable.
     */
    public static Parsed parse( final List<String> lines, final String keyPrefix ) {
        final List<Entry> entries = new ArrayList<>();
        final List<String> commented = new ArrayList<>();
        final List<String> duplicates = new ArrayList<>();
        final Set<String> seen = new LinkedHashSet<>();
        final List<String> block = new ArrayList<>();   // comment lines since the last blank/non-comment line
        String section = null;

        for( int i = 0; i < lines.size(); i++ ) {
            final String raw = lines.get( i );
            final String line = raw.strip();
            if( line.isEmpty() ) {
                block.clear();
                continue;
            }
            final Matcher sec = SECTION.matcher( line );
            if( sec.matches() ) {
                section = sec.group( 1 ).strip();
                block.clear();
                continue;
            }
            if( line.startsWith( "#" ) || line.startsWith( "!" ) ) {
                consumeComment( line, keyPrefix, commented, block );
                continue;
            }
            final Matcher kv = KEY_VALUE.matcher( line );
            if( !kv.matches() ) {
                block.clear();
                continue;
            }
            final String key = kv.group( 1 );
            final String value = kv.group( 2 ).strip();
            if( key.startsWith( keyPrefix ) ) {
                if( !seen.add( key ) && !duplicates.contains( key ) ) {
                    duplicates.add( key );
                }
                entries.add( toEntry( key, value, block, section, i + 1 ) );
            }
            block.clear();
        }
        return new Parsed( List.copyOf( entries ), List.copyOf( commented ), List.copyOf( duplicates ) );
    }

    /**
     * Consumes one comment line. A commented-out declaration of an in-scope key is recorded as
     * such and terminates the current comment block (it documents the key that is commented out,
     * not the next live one); every other comment line accumulates as description text.
     *
     */
    private static void consumeComment( final String line, final String keyPrefix,
                                        final List<String> commented, final List<String> block ) {
        final Matcher ck = COMMENTED_KEY.matcher( line );
        if( ck.matches() && ck.group( 1 ).startsWith( keyPrefix ) ) {
            commented.add( ck.group( 1 ) );
            block.clear();
        } else {
            block.add( line.substring( 1 ).strip() );
        }
    }

    private static Entry toEntry( final String key, final String value, final List<String> block,
                                  final String section, final int line ) {
        final List<String> description = new ArrayList<>();
        StringBuilder type = null;
        StringBuilder blankMeans = null;
        final StringBuilder source = new StringBuilder( "properties" );
        String activeDirective = null;   // name of the directive currently being continued, if any
        for( final String c : block ) {
            if( c.isEmpty() ) {
                continue;
            }
            final Matcher d = DIRECTIVE.matcher( c );
            if( d.matches() ) {
                final String v = d.group( 2 ).strip();
                activeDirective = d.group( 1 );
                switch( activeDirective ) {
                    case "Type" -> type = new StringBuilder( v );
                    case "Blank means" -> blankMeans = new StringBuilder( v );
                    default -> { source.setLength( 0 ); source.append( v ); }
                }
            } else if( activeDirective != null ) {
                // A non-directive line following a directive is that directive's continuation
                // (directives are written last in the block, immediately before the key), joined
                // with a single space rather than becoming a separate description line.
                switch( activeDirective ) {
                    case "Type" -> type.append( ' ' ).append( c );
                    case "Blank means" -> blankMeans.append( ' ' ).append( c );
                    default -> source.append( ' ' ).append( c );
                }
            } else {
                description.add( c );
            }
        }
        return new Entry( key, value, List.copyOf( description ), type == null ? null : type.toString(),
                          blankMeans == null ? null : blankMeans.toString(), source.toString(), section, line );
    }
}
