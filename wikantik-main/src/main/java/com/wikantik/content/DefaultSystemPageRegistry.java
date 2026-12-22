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
package com.wikantik.content;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.wikantik.api.core.Engine;
import com.wikantik.api.managers.PageManager;
import com.wikantik.page.subsystem.PageSubsystemBridge;

import java.io.File;
import java.io.IOException;
import java.net.JarURLConnection;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Default implementation of {@link SystemPageRegistry} that auto-discovers system pages
 * from the {@code wikantik-wikipages} JAR on the classpath at startup.
 *
 * <p>Discovery works by locating the well-known resource {@code About.md} via the
 * thread context classloader, then enumerating all sibling {@code *.md} entries in
 * the same JAR (or directory in dev mode). The {@code .md} suffix is stripped to
 * produce page names.
 *
 * <p>All state is set once by {@link #initialize} at engine start and only read afterwards; the fields are not
 * volatile, so the registry must not be reinitialised while in use.
 *
 * @since 3.0.7
 */
public class DefaultSystemPageRegistry implements com.wikantik.api.managers.SystemPageRegistry {

    private static final Logger LOG = LogManager.getLogger( DefaultSystemPageRegistry.class );

    /** The well-known resource used as an anchor to find the wiki pages location. */
    private static final String ANCHOR_RESOURCE = "About.md";

    /** Suffix of a system page resource; stripped to get the page name. */
    private static final String PAGE_SUFFIX = ".md";

    /**
     * System pages that stay editable via MCP {@code update_page} when no
     * {@link com.wikantik.api.managers.SystemPageRegistry#PROP_MCP_EDITABLE}
     * override is configured. {@code About} is editorial default content (and the
     * discovery anchor) and {@code Main} is the front page, an ordinary page that
     * agents maintain; both must remain curator-maintainable through the agent
     * surface. Destructive ops (delete/rename) stay blocked separately.
     */
    private static final Set<String> DEFAULT_MCP_EDITABLE = Set.of( "About", "Main" );

    private Set<String> systemPageNames = Collections.emptySet();
    private List<Pattern> extraPatterns = Collections.emptyList();
    private Set<String> mcpEditableNames = DEFAULT_MCP_EDITABLE;

    @Override
    public void initialize( final Engine engine, final Properties props ) {
        final Set<String> discovered = discoverSystemPages();
        systemPageNames = Collections.unmodifiableSet( discovered );

        extraPatterns = parseExtraPatterns( props );
        mcpEditableNames = parseMcpEditable( props );

        LOG.info( "SystemPageRegistry initialized: {} system pages discovered, {} extra patterns, {} MCP-editable",
                  systemPageNames.size(), extraPatterns.size(), mcpEditableNames.size() );
        LOG.debug( "System pages: {}; MCP-editable: {}", systemPageNames, mcpEditableNames );

        warnOnUnreachableSystemPages( engine );
    }

    /**
     * Logs a warning for any system page discovered on the classpath that the
     * configured {@link PageManager} cannot resolve. Drift here means the wiki
     * advertises and write-protects a page (e.g. {@code CSSRibbon}) that readers
     * will get a 404 for — usually a sign the page provider directory wasn't
     * seeded from the {@code wikantik-wikipages} JAR. Best-effort: any failure
     * (PageManager not yet available, provider error) is logged at debug level and skipped.
     */
    private void warnOnUnreachableSystemPages( final Engine engine ) {
        if ( engine == null || systemPageNames.isEmpty() ) {
            return;
        }
        try {
            final PageManager pageManager = PageSubsystemBridge.fromLegacyEngine( engine ).pages();
            if ( pageManager == null ) {
                return;
            }
            final List<String> missing = new ArrayList<>();
            for ( final String name : systemPageNames ) {
                try {
                    if ( !pageManager.pageExists( name ) ) {
                        missing.add( name );
                    }
                } catch ( final Exception e ) {
                    LOG.debug( "pageExists check failed for system page {}: {}", name, e.getMessage() );
                }
            }
            if ( !missing.isEmpty() ) {
                LOG.warn( "{} system page(s) discovered on the classpath are not resolvable via PageManager — "
                        + "the page provider directory may be missing wikipages JAR content. Missing: {}",
                        missing.size(), missing );
            }
        } catch ( final Exception e ) {
            LOG.debug( "system-page reachability check skipped: {}", e.getMessage() );
        }
    }

    @Override
    public boolean isSystemPage( final String pageName ) {
        if ( pageName == null ) {
            return false;
        }
        if ( systemPageNames.contains( pageName ) ) {
            return true;
        }
        for ( final Pattern pattern : extraPatterns ) {
            if ( pattern.matcher( pageName ).matches() ) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean isMcpEditable( final String pageName ) {
        return pageName != null && mcpEditableNames.contains( pageName );
    }

    @Override
    public Set<String> getSystemPageNames() {
        return systemPageNames;
    }

    /**
     * Discovers system page names by finding {@code About.md} on the classpath
     * and enumerating sibling {@code *.md} resources.
     */
    private Set<String> discoverSystemPages() {
        final Set<String> names = new HashSet<>();
        final ClassLoader cl = Thread.currentThread().getContextClassLoader();
        if ( cl == null ) {
            LOG.warn( "No thread context classloader available; cannot discover system pages" );
            return names;
        }

        final URL anchorUrl = cl.getResource( ANCHOR_RESOURCE );
        if ( anchorUrl == null ) {
            LOG.warn( "Could not find {} on classpath; system page discovery skipped", ANCHOR_RESOURCE );
            return names;
        }

        LOG.debug( "Found anchor resource at: {}", anchorUrl );

        final String protocol = anchorUrl.getProtocol();
        if ( "jar".equals( protocol ) ) {
            discoverFromJar( anchorUrl, names );
        } else if ( "file".equals( protocol ) ) {
            discoverFromDirectory( anchorUrl, names );
        } else {
            LOG.warn( "Unsupported protocol '{}' for system page discovery", protocol );
        }

        return names;
    }

    /**
     * Enumerates {@code *.md} entries from a JAR file.
     */
    private void discoverFromJar( final URL anchorUrl, final Set<String> names ) {
        try {
            final JarURLConnection jarConn = ( JarURLConnection ) anchorUrl.openConnection();
            // Determine the directory prefix within the JAR (e.g., "" for root or "some/path/")
            final String entryName = jarConn.getEntryName(); // e.g., "About.md" or "path/About.md"
            final String prefix;
            final int lastSlash = entryName.lastIndexOf( '/' );
            if ( lastSlash >= 0 ) {
                prefix = entryName.substring( 0, lastSlash + 1 );
            } else {
                prefix = "";
            }

            try ( JarFile jarFile = jarConn.getJarFile() ) {
                final Enumeration<JarEntry> entries = jarFile.entries();
                while ( entries.hasMoreElements() ) {
                    final JarEntry entry = entries.nextElement();
                    final String name = entry.getName();
                    if ( !entry.isDirectory() && name.startsWith( prefix ) && name.endsWith( PAGE_SUFFIX ) ) {
                        // Strip prefix and .md suffix
                        final String pageName = name.substring( prefix.length(), name.length() - PAGE_SUFFIX.length() );
                        if ( !pageName.contains( "/" ) && !pageName.isEmpty() ) {
                            names.add( pageName );
                        }
                    }
                }
            }
        } catch ( final IOException e ) {
            LOG.error( "Error reading JAR for system page discovery: {}", e.getMessage(), e );
        }
    }

    /**
     * Enumerates {@code *.md} files from a filesystem directory (dev mode).
     */
    private void discoverFromDirectory( final URL anchorUrl, final Set<String> names ) {
        try {
            final Path anchorPath = new File( anchorUrl.toURI() ).toPath();
            final Path dir = anchorPath.getParent();
            if ( dir == null || !Files.isDirectory( dir ) ) {
                return;
            }

            try ( DirectoryStream<Path> stream = Files.newDirectoryStream( dir, "*.md" ) ) {
                for ( final Path file : stream ) {
                    final Path fileNamePath = file.getFileName();
                    if ( fileNamePath == null ) {
                        continue;
                    }
                    final String fileName = fileNamePath.toString();
                    final String pageName = fileName.substring( 0, fileName.length() - PAGE_SUFFIX.length() );
                    names.add( pageName );
                }
            }
        } catch ( final URISyntaxException | IOException e ) {
            LOG.error( "Error reading directory for system page discovery: {}", e.getMessage(), e );
        }
    }

    /**
     * Parses the set of system pages that remain editable via MCP {@code update_page}.
     * An absent property yields the built-in default ({@link #DEFAULT_MCP_EDITABLE});
     * an explicit value replaces the default entirely, so an empty string re-protects
     * every system page.
     */
    private Set<String> parseMcpEditable( final Properties props ) {
        final String raw = props.getProperty( PROP_MCP_EDITABLE );
        if ( raw == null ) {
            return DEFAULT_MCP_EDITABLE;
        }
        final Set<String> names = new HashSet<>();
        for ( final String name : raw.split( "," ) ) {
            final String trimmed = name.trim();
            if ( !trimmed.isEmpty() ) {
                names.add( trimmed );
            }
        }
        return Collections.unmodifiableSet( names );
    }

    /**
     * Parses extra system page patterns from properties.
     */
    private List<Pattern> parseExtraPatterns( final Properties props ) {
        final List<Pattern> patterns = new ArrayList<>();
        final String patternsStr = props.getProperty( PROP_EXTRA_PATTERNS );
        if ( patternsStr != null && !patternsStr.isEmpty() ) {
            for ( final String patternStr : patternsStr.split( "," ) ) {
                try {
                    patterns.add( Pattern.compile( patternStr.trim() ) );
                } catch ( final PatternSyntaxException e ) {
                    LOG.warn( "Invalid extra system page pattern '{}': {}", patternStr, e.getMessage() );
                }
            }
        }
        return Collections.unmodifiableList( patterns );
    }
}
