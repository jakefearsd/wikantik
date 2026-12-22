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
package com.wikantik.ui;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.wikantik.InternalWikiException;
import com.wikantik.api.core.Command;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.providers.WikiProvider;
import com.wikantik.api.spi.Wiki;
import com.wikantik.auth.GroupPrincipal;
import com.wikantik.page.subsystem.PageSubsystemBridge;
import com.wikantik.parser.MarkupParser;
import com.wikantik.util.TextUtil;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;


/**
 * <p>Default implementation for {@link CommandResolver}</p>
 *
 * @since 2.4.22
 */
public class DefaultCommandResolver implements CommandResolver {

    /** Private map with request contexts as keys, Commands as values */
    private static final Map< String, Command > CONTEXTS;

    /** Private map with route paths as keys, Commands as values */
    private static final Map< String, Command > ROUTES;

    /* Store the route-path-to-Command and context-to-Command mappings */
    static {
        CONTEXTS = new HashMap<>();
        ROUTES = new HashMap<>();
        final Command[] commands = GenericCommand.allCommands();
        for( final Command command : commands ) {
            ROUTES.put( command.getRoutePath(), command );
            CONTEXTS.put( command.getRequestContext(), command );
        }
    }

    private static final Logger LOG = LogManager.getLogger( DefaultCommandResolver.class );

    private final Engine engine;

    /** If true, we'll also consider english plurals (+s) a match. */
    private final boolean matchEnglishPlurals;

    /** Stores special page names as keys, and Commands as values. Filled by the constructor and only read afterwards, so one resolver serves all request threads. */
    private final Map<String, Command> specialPages;

    /**
     * Constructs a CommandResolver for a given Engine. This constructor will extract the special page references for this wiki and
     * store them in a cache used for resolution.
     *
     * @param engine the wiki engine
     * @param properties the properties used to initialize the wiki
     */
    public DefaultCommandResolver( final Engine engine, final Properties properties ) {
        this.engine = engine;
        specialPages = new HashMap<>();

        // Skim through the properties and look for anything with the "special page" prefix. Create maps that allow us look up
        // the correct Command based on special page name. If a matching command isn't found, create a RedirectCommand.
        for( final String key : properties.stringPropertyNames() ) {
            if ( key.startsWith( PROP_SPECIALPAGE ) ) {
                String specialPage = key.substring( PROP_SPECIALPAGE.length() );
                String routePath = properties.getProperty( key );
                if ( routePath != null ) {
                    specialPage = specialPage.trim();
                    routePath = routePath.trim();
                    Command command = ROUTES.get( routePath );
                    if ( command == null ) {
                        final Command redirect = GenericCommand.REDIRECT;
                        command = redirect.targetedCommand( routePath );
                    }
                    specialPages.put( specialPage, command );
                }
            }
        }

        // Do we match plurals?
        matchEnglishPlurals = TextUtil.getBooleanProperty( properties, Engine.PROP_MATCHPLURALS, true );
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Command findCommand( final HttpServletRequest request, final String defaultContext ) {
        // Corner case if request is null
        if ( request == null ) {
            return CommandResolver.findCommand( defaultContext );
        }

        // Determine the name of the page (which may be null)
        String pageName = extractPageFromParameter( defaultContext, request );

        final Command command = selectCommand( request, defaultContext, pageName );

        // For GenericCommand.PAGE_VIEW, default to front page if a page wasn't supplied
        if( GenericCommand.PAGE_VIEW.equals( command ) && pageName == null ) {
            pageName = engine.getFrontPage();
        }

        return targetCommand( command, request, pageName );
    }

    /**
     * Picks the untargeted command, first match wins: a special page named by the page parameter, then the
     * request's route path, then the default context. The order matters because a special-page name must beat
     * the path, and the default context is the only fallback that can fail (an unknown context is a caller bug).
     *
     * @throws IllegalArgumentException if nothing matches and {@code defaultContext} is not a known context
     */
    private Command selectCommand( final HttpServletRequest request, final String defaultContext, final String pageName ) {
        Command command = ( pageName != null ) ? specialPages.get( pageName ) : null;
        if ( command == null ) {
            command = extractCommandFromPath( request );
        }
        if ( command == null ) {
            command = CONTEXTS.get( defaultContext );
            if ( command == null ) {
                throw new IllegalArgumentException( "Wiki context " + defaultContext + " is illegal." );
            }
        }
        return command;
    }

    /**
     * Binds the selected command to its target, if it needs one: a page command to the resolved page, the
     * create-group command to this wiki, a group command to the named group. The first applicable target wins;
     * otherwise the command is returned untargeted.
     */
    private Command targetCommand( final Command command, final HttpServletRequest request, final String pageName ) {
        // If we were passed a page parameter, try to resolve it
        if ( command instanceof GenericCommand gc && gc.isPageCommand() && pageName != null ) {
            // If there's a matching WikiPage, "wrap" the command
            final Page page = resolvePage( request, pageName );
            return gc.targetedCommand( page );
        }

        // If "create group" command, target this wiki
        final String wiki = engine.getApplicationName();
        if ( GenericCommand.WIKI_CREATE_GROUP.equals( command ) ) {
            return GenericCommand.WIKI_CREATE_GROUP.targetedCommand( wiki );
        }

        // If group command, see if we were passed a group name
        if( command instanceof GenericCommand gc2 && gc2.isGroupCommand() ) {
            String groupName = request.getParameter( "group" );
            groupName = TextUtil.replaceEntities( groupName );
            if ( groupName != null && !groupName.isEmpty() ) {
                final GroupPrincipal group = new GroupPrincipal( groupName );
                return command.targetedCommand( group );
            }
        }

        // No page provided; return an "ordinary" command
        return command;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public String getFinalPageName( final String page ) throws ProviderException {
        boolean isThere = simplePageExists( page );
        String  finalName = page;

        if ( !isThere && matchEnglishPlurals ) {
            finalName = page.endsWith( "s" )
                    ? page.substring( 0, page.length() - 1 )
                    : page + "s";
            isThere = simplePageExists( finalName );
        }

        if( !isThere ) {
            finalName = MarkupParser.wikifyLink( page );
            isThere = simplePageExists(finalName);

            if( !isThere && matchEnglishPlurals ) {
                finalName = finalName.endsWith( "s" )
                        ? finalName.substring( 0, finalName.length() - 1 )
                        : finalName + "s";
                isThere = simplePageExists( finalName );
            }
        }

        return isThere ? finalName : null;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public String getSpecialPageReference( final String page ) {
        final Command command = specialPages.get( page );
        if ( command != null ) {
            return com.wikantik.core.subsystem.CoreSubsystemBridge.fromLegacyEngine( engine ).urlConstructor().makeURL( command.getRequestContext(), command.getURLPattern(), null );
        }

        return null;
    }

    /**
     * Extracts a Command based on the route path of an HTTP request. If the path requested matches a Command's <code>getRoutePath()</code>
     * value, that Command is returned.
     *
     * @param request the HTTP request
     * @return the resolved Command, or <code>null</code> if not found
     */
    protected Command extractCommandFromPath( final HttpServletRequest request ) {
        String path = request.getServletPath();

        // Take everything to right of initial / and left of # or ?
        final int hashMark = path.indexOf( '#' );
        if ( hashMark != -1 ) {
            path = path.substring( 0, hashMark );
        }
        final int questionMark = path.indexOf( '?' );
        if ( questionMark != -1 ) {
            path = path.substring( 0, questionMark );
        }
        if ( path.startsWith( "/" ) ) {
            path = path.substring( 1 );
        }

        // Find special page reference?
        for( final Map.Entry< String, Command > entry : specialPages.entrySet() ) {
            final Command specialCommand = entry.getValue();
            if( specialCommand.getRoutePath().equals( path ) ) {
                return specialCommand;
            }
        }

        // Still haven't found a matching command? Ok, see if we match against our standard list of route paths
        if ( !path.isEmpty() && ROUTES.containsKey( path ) ) {
            return ROUTES.get( path );
        }

        return null;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public String extractPageFromParameter( final String requestContext, final HttpServletRequest request ) {
        // Extract the page name from the URL directly
        try {
            String page = com.wikantik.core.subsystem.CoreSubsystemBridge.fromLegacyEngine( engine ).urlConstructor().parsePage( requestContext, request, engine.getContentEncoding() );
            if ( page != null ) {
                try {
                    // Look for singular/plural variants; if one not found, take the one the user supplied
                    final String finalPage = getFinalPageName( page );
                    if ( finalPage != null ) {
                        page = finalPage;
                    }
                } catch( final ProviderException e ) {
                    LOG.warn( "getFinalPageName( {} ) failed while resolving page from request parameter, keeping the supplied name: {}",
                              page, e.getMessage() );
                }
                return page;
            }
        } catch( final IOException e ) {
            LOG.error( "Unable to create context", e );
            throw new InternalWikiException( "Big internal booboo, please check logs." , e );
        }

        // Didn't resolve; return null
        return null;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Page resolvePage( final HttpServletRequest request, String page ) {
        // See if the user included a version parameter
        int version = WikiProvider.LATEST_VERSION;
        final String rev = request.getParameter( "version" );
        if ( rev != null ) {
            try {
                version = Integer.parseInt( rev );
            } catch( final NumberFormatException e ) {
                LOG.debug( "Ignoring non-numeric version parameter '{}': {}", rev, e.getMessage() );
                // This happens a lot with bots or other guys who are trying to test if we are vulnerable to e.g. XSS attacks.  We catch
                // it here so that the admin does not get tons of mail.
            }
        }

        Page wikipage = PageSubsystemBridge.fromLegacyEngine( engine ).pages().getPage( page, version );
        if ( wikipage == null ) {
            page = MarkupParser.cleanLink( page );
            wikipage = Wiki.contents().page( engine, page );
        }
        return wikipage;
    }

    /**
     * Determines whether a "page" exists by examining the list of special pages and querying the page manager.
     *
     * @param page the page to seek
     * @return <code>true</code> if the page exists, <code>false</code> otherwise
     * @throws ProviderException if the underlyng page provider that locates pages
     * throws an exception
     */
    protected boolean simplePageExists( final String page ) throws ProviderException {
        return specialPages.containsKey( page )
                || PageSubsystemBridge.fromLegacyEngine( engine ).pages().pageExists( page );
    }

}
