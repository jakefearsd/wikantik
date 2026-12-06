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

import com.wikantik.api.Release;
import com.wikantik.api.core.Engine;
import com.wikantik.api.exceptions.WikiException;
import com.wikantik.url.URLConstructor;
import com.wikantik.util.TextUtil;
import jakarta.servlet.ServletContext;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.File;
import java.io.UnsupportedEncodingException;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.Enumeration;
import java.util.Properties;

/**
 * The engine's property-derived settings: the wiki properties themselves, the working and template directories, the
 * front page, the content encoding, the start time, and the servlet context and root path the engine is bound to.
 *
 * <p>Extracted from {@link WikiEngine} so the engine stays a facade over cohesive collaborators; the {@code Engine}
 * accessors on {@code WikiEngine} delegate here. Invariant: apart from the servlet binding made by the constructor,
 * every field is written by {@link #begin} and {@link #configure} during {@code initialize}, before the engine
 * reports itself configured. Logs under the {@code WikiEngine} logger, as the code did before it moved.</p>
 */
final class EngineSettings {

    private static final Logger LOG = LogManager.getLogger( WikiEngine.class );

    /** The wiki properties the engine was initialized with. */
    private Properties properties;

    /** Should the user info be saved with the page data as well? */
    private boolean saveUserInfo = true;

    /** If true, uses UTF8 encoding for all data */
    private volatile boolean useUTF8 = true;

    /** The file path to the basic URL.  When not running as a servlet, it defaults to the user's current directory. */
    private String rootPath = System.getProperty( "user.dir" );

    /** The ServletContext the engine runs in; null when it is not running inside a servlet container (tests). */
    private ServletContext servletContext;

    /** The template path, relative to "templates". */
    private String templateDir;

    /** The default front page name.  Defaults to "Main". */
    private String frontPage;

    /** The time when the engine was started. */
    private Date startTime;

    /** The location of the work directory. */
    private String workDir;

    /** Binds the servlet context (may be null) and, when there is one, stashes the engine on it and takes its root path. */
    void bindServletContext( final ServletContext context, final WikiEngine engine ) {
        this.servletContext = context;
        if ( context != null ) {
            context.setAttribute( WikiEngineInstances.ATTR_WIKIENGINE, engine );
            rootPath = context.getRealPath( "/" );
        }
    }

    /** First step of {@code initialize}: records the start time and the properties. */
    void begin( final Properties props ) {
        startTime  = new Date();
        properties = props;
    }

    /**
     *  Resolves and validates the working directory, then loads the core engine
     *  properties (encoding, user-info storage, front page, template directory).
     */
    void configure( final Properties props ) throws WikiException {
        createAndFindWorkingDirectory( props );

        useUTF8        = StandardCharsets.UTF_8.name().equals( TextUtil.getStringProperty( props, Engine.PROP_ENCODING, StandardCharsets.ISO_8859_1.name() ) );
        saveUserInfo   = TextUtil.getBooleanProperty( props, Engine.PROP_STOREUSERNAME, saveUserInfo );
        frontPage      = TextUtil.getStringProperty( props, Engine.PROP_FRONTPAGE, "Main" );
        templateDir    = TextUtil.getStringProperty( props, Engine.PROP_TEMPLATEDIR, "default" );
        enforceValidTemplateDirectory();
    }

    private void createAndFindWorkingDirectory( final Properties props ) throws WikiException {
        workDir = TextUtil.getStringProperty( props, Engine.PROP_WORKDIR, null );

        final File workDirFile = new File( workDir );
        try {
            final boolean created = workDirFile.mkdirs();
            if( !created && !workDirFile.exists() ) {
                LOG.warn( "mkdirs() reported failure and the working directory still does not exist: {}", workDir );
            }
        } catch( final SecurityException e ) {
            LOG.fatal( "Unable to find or create the working directory: {}", workDir, e );
            throw new WikiException( "Unable to find or create the working dir: " + workDir, e );
        }

        //  A bunch of sanity checks — this is the authoritative check for whether the
        //  directory actually exists now (mkdirs() can return false for a directory
        //  that already existed, which is not itself a failure).
        checkWorkingDirectory( !workDirFile.exists(), "Work directory does not exist: " + workDir );
        checkWorkingDirectory( !workDirFile.canRead(), "No permission to read work directory: " + workDir );
        checkWorkingDirectory( !workDirFile.canWrite(), "No permission to write to work directory: " + workDir );
        checkWorkingDirectory( !workDirFile.isDirectory(), "wikantik.workDir does not point to a directory: " + workDir );

        LOG.info( "JSPWiki working directory is '{}'", workDir );
    }

    /** Throws a {@link WikiException} carrying {@code errMsg} when {@code condition} holds. */
    static void checkWorkingDirectory( final boolean condition, final String errMsg ) throws WikiException {
        if( condition ) {
            throw new WikiException( errMsg );
        }
    }

    /**
     * Checks if the template directory specified in the wiki's properties actually exists. If it doesn't, then {@code templateDir} is
     * set to {@link Engine#DEFAULT_TEMPLATE_NAME}.
     * <p>
     * This checks the existence of the <tt>ViewTemplate.jsp</tt> file, which exists in every template using {@code servletContext.getRealPath("/")}.
     * <p>
     * {@code servletContext.getRealPath("/")} can return {@code null} on certain servers/conditions (f.ex, packed wars), an extra check
     * against {@code servletContext.getResource} is made.
     */
    private void enforceValidTemplateDirectory() {
        if( servletContext != null ) {
            final String viewTemplate = "templates" + File.separator + templateDir + File.separator + "ViewTemplate.jsp";
            boolean exists = new File( servletContext.getRealPath( "/" ) + viewTemplate ).exists();
            if( !exists ) {
                try {
                    final URL url = servletContext.getResource( viewTemplate );
                    exists = url != null && StringUtils.isNotEmpty( url.getFile() );
                } catch( final MalformedURLException e ) {
                    LOG.warn( "template not found with viewTemplate {}", viewTemplate );
                }
            }
            if( !exists ) {
                // Only warn when an explicit non-default template was configured but is missing.
                // The "couldn't find default, falling back to default" case is the boot-time
                // happy path for a wiki without a custom template — silent it.
                if ( ! Engine.DEFAULT_TEMPLATE_NAME.equals( templateDir ) ) {
                    LOG.warn( "Configured template '{}' not found — falling back to '{}'.",
                            templateDir, Engine.DEFAULT_TEMPLATE_NAME );
                }
                templateDir = Engine.DEFAULT_TEMPLATE_NAME;
            }
        }
    }

    /** See {@link Engine#getAllInterWikiLinks()}. */
    Collection< String > allInterWikiLinks() {
        final var list = new ArrayList< String >();
        for( final Enumeration< ? > i = properties.propertyNames(); i.hasMoreElements(); ) {
            final String prop = ( String )i.nextElement();
            if( prop.startsWith( Engine.PROP_INTERWIKIREF ) ) {
                list.add( prop.substring( prop.lastIndexOf( '.' ) + 1 ) );
            }
        }

        return list;
    }

    /** See {@link Engine#getAllInlinedImagePatterns()}. */
    Collection< String > allInlinedImagePatterns() {
        final var ptrnlist = new ArrayList< String >();
        for( final Enumeration< ? > e = properties.propertyNames(); e.hasMoreElements(); ) {
            final String name = ( String )e.nextElement();
            if( name.startsWith( Engine.PROP_INLINEIMAGEPTRN ) ) {
                ptrnlist.add( TextUtil.getStringProperty( properties, name, null ) );
            }
        }

        if( ptrnlist.isEmpty() ) {
            ptrnlist.add( Engine.DEFAULT_INLINEPATTERN );
        }

        return ptrnlist;
    }

    /** See {@link Engine#getInterWikiURL(String)}. */
    String interWikiURL( final String wikiName ) {
        return TextUtil.getStringProperty( properties, Engine.PROP_INTERWIKIREF + wikiName, null );
    }

    /** See {@link Engine#getApplicationName()}. */
    String applicationName() {
        final String appName = TextUtil.getStringProperty( properties, Engine.PROP_APPNAME, Release.APPNAME );
        return TextUtil.cleanString( appName, TextUtil.PUNCTUATION_CHARS_ALLOWED );
    }

    /** See {@link Engine#getURL(String, String, String)}: a null page name means the front page. */
    String url( final URLConstructor urlConstructor, final String context, final String pageName, final String params ) {
        return urlConstructor.makeURL( context, pageName == null ? frontPage : pageName, params );
    }

    /** See {@link Engine#encodeName(String)}. */
    String encodeName( final String pagename ) {
        try {
            return URLEncoder.encode( pagename, useUTF8 ? StandardCharsets.UTF_8.name() : StandardCharsets.ISO_8859_1.name() );
        } catch( final UnsupportedEncodingException e ) {
            throw new InternalWikiException( "ISO-8859-1 not a supported encoding!?!  Your platform is borked." , e);
        }
    }

    /** See {@link Engine#decodeName(String)}. */
    String decodeName( final String pagerequest ) {
        try {
            return URLDecoder.decode( pagerequest, useUTF8 ? StandardCharsets.UTF_8.name() : StandardCharsets.ISO_8859_1.name() );
        } catch( final UnsupportedEncodingException e ) {
            throw new InternalWikiException("ISO-8859-1 not a supported encoding!?!  Your platform is borked.", e);
        }
    }

    /** See {@link Engine#getContentEncoding()}. */
    Charset contentEncoding() {
        if( useUTF8 ) {
            return StandardCharsets.UTF_8;
        }
        return StandardCharsets.ISO_8859_1;
    }

    Properties properties() {
        return properties;
    }

    String workDir() {
        return workDir;
    }

    String templateDir() {
        return templateDir;
    }

    String frontPage() {
        return frontPage;
    }

    /** A copy of the start time, so callers cannot move it. */
    Date startTime() {
        return ( Date )startTime.clone();
    }

    String rootPath() {
        return rootPath;
    }

    ServletContext servletContext() {
        return servletContext;
    }

    /** See {@link Engine#getBaseURL()}: the servlet context path, or empty (the ROOT path) with no servlet context. */
    String baseURL() {
        return servletContext == null ? "" : servletContext.getContextPath();
    }
}
