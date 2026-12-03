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

package com.wikantik.plugin;

import org.apache.commons.lang3.ClassUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.wikantik.markdown.extensions.blockids.BlockIdAttributeProvider;
import com.wikantik.api.core.Context;
import com.wikantik.api.core.Engine;
import com.wikantik.api.exceptions.PluginException;
import com.wikantik.api.plugin.InitializablePlugin;
import com.wikantik.api.plugin.Plugin;
import com.wikantik.modules.BaseModuleManager;
import com.wikantik.modules.WikiModuleInfo;
import com.wikantik.preferences.Preferences;
import com.wikantik.util.ClassUtil;
import com.wikantik.util.FileUtil;
import com.wikantik.util.TextUtil;
import com.wikantik.util.XHTML;
import com.wikantik.util.XhtmlUtil;
import com.wikantik.util.XmlUtil;
import org.jdom2.Element;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StreamTokenizer;
import java.io.StringReader;
import java.io.StringWriter;
import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Properties;
import java.util.ResourceBundle;
import java.util.StringTokenizer;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 *  Manages plugin classes.  There exists a single instance of PluginManager
 *  per each instance of Engine, that is, each JSPWiki instance.
 *  <P>
 *  A plugin is defined to have three parts:
 *  <OL>
 *    <li>The plugin class
 *    <li>The plugin parameters
 *    <li>The plugin body
 *  </ol>
 *
 *  For example, in the following line of code:
 *  <pre>
 *  [{INSERT com.wikantik.plugin.FunnyPlugin  foo='bar'
 *  blob='goo'
 *
 *  abcdefghijklmnopqrstuvw
 *  01234567890}]
 *  </pre>
 *
 *  The plugin class is "com.wikantik.plugin.FunnyPlugin", the
 *  parameters are "foo" and "blob" (having values "bar" and "goo",
 *  respectively), and the plugin body is then
 *  "abcdefghijklmnopqrstuvw\n01234567890".   The plugin body is
 *  accessible via a special parameter called "_body".
 *  <p>
 *  If the parameter "debug" is set to "true" for the plugin,
 *  JSPWiki will output debugging information directly to the page if there
 *  is an exception.
 *  <P>
 *  The class name can be shortened, and marked without the package.
 *  For example, "FunnyPlugin" would be expanded to
 *  "com.wikantik.plugin.FunnyPlugin" automatically.  It is also
 *  possible to define other packages, by setting the
 *  "wikantik.plugin.searchPath" property.  See the included
 *  wikantik.properties file for examples.
 *  <P>
 *  Even though the nominal way of writing the plugin is
 *  <pre>
 *  [{INSERT pluginclass WHERE param1=value1...}],
 *  </pre>
 *  it is possible to shorten this quite a lot, by skipping the
 *  INSERT, and WHERE words, and dropping the package name.  For
 *  example:
 *
 *  <pre>
 *  [{INSERT com.wikantik.plugin.Counter WHERE name='foo'}]
 *  </pre>
 *
 *  is the same as
 *  <pre>
 *  [{Counter name='foo'}]
 *  </pre>
 *  <h3>Plugin property files</h3>
 *  <p>
 *  Since 2.3.25 you can also define a generic plugin XML properties file per
 *  each JAR file.
 *  <pre>
 *  <modules>
 *   <plugin class="com.wikantik.foo.TestPlugin">
 *       <author>Janne Jalkanen</author>
 *       <script>foo.js</script>
 *       <stylesheet>foo.css</stylesheet>
 *       <alias>code</alias>
 *   </plugin>
 *   <plugin class="com.wikantik.foo.TestPlugin2">
 *       <author>Janne Jalkanen</author>
 *   </plugin>
 *   </modules>
 *  </pre>
 *  <h3>Plugin lifecycle</h3>
 *
 *  <p>Plugin can implement multiple interfaces to let JSPWiki know at which stages they should
 *  be invoked:
 *  <ul>
 *  <li>InitializablePlugin: If your plugin implements this interface, the initialize()-method is
 *      called once for this class
 *      before any actual execute() methods are called.  You should use the initialize() for e.g.
 *      precalculating things.  But notice that this method is really called only once during the
 *      entire Engine lifetime.  The InitializablePlugin is available from 2.5.30 onwards.</li>
 *  <li>ParserStagePlugin: If you implement this interface, the executeParse() method is called
 *      when JSPWiki is forming the DOM tree.  You will receive an incomplete DOM tree, as well
 *      as the regular parameters.  However, since JSPWiki caches the DOM tree to speed up later
 *      places, which means that whatever this method returns would be irrelevant.  You can do some DOM
 *      tree manipulation, though.  The ParserStagePlugin is available from 2.5.30 onwards.</li>
 *  <li>Plugin: The regular kind of plugin which is executed at every rendering stage.  Each
 *      new page load is guaranteed to invoke the plugin, unlike with the ParserStagePlugins.</li>
 *  </ul>
 *
 *  @since 1.6.1
 */
public class DefaultPluginManager extends BaseModuleManager implements PluginManager {

    private static final String PLUGIN_INSERT_PATTERN = "\\{?(INSERT)?\\s*([\\w\\._]+)[ \\t]*(WHERE)?[ \\t]*";
    private static final Logger LOG = LogManager.getLogger( DefaultPluginManager.class );
    private static final String DEFAULT_FORMS_PACKAGE = "com.wikantik.forms";

    private final ArrayList< String > searchPath = new ArrayList<>();
    private final ArrayList< String > externalJars = new ArrayList<>();
    private final Pattern pluginPattern;
    private boolean pluginsEnabled = true;

    /** Keeps a list of all known plugin classes. */
    // ConcurrentHashMap: newWikiPlugin() lazily registers plugins from concurrent
    // page-render threads while modules() iterates the same map.
    private final Map< String, WikiPluginInfo > pluginClassMap = new ConcurrentHashMap<>();

    /**
     *  Create a new PluginManager.
     *
     *  @param engine Engine which owns this manager.
     *  @param props Contents of a "wikantik.properties" file.
     */
    public DefaultPluginManager( final Engine engine, final Properties props ) {
        super( engine );
        final String packageNames = props.getProperty( Engine.PROP_SEARCHPATH );
        if ( packageNames != null ) {
            final StringTokenizer tok = new StringTokenizer( packageNames, "," );
            while( tok.hasMoreTokens() ) {
                searchPath.add( tok.nextToken().trim() );
            }
        }

        final String externalJarsStr = props.getProperty( PROP_EXTERNALJARS );
        if( externalJarsStr != null ) {
            final StringTokenizer tok = new StringTokenizer( externalJarsStr, "," );
            while( tok.hasMoreTokens() ) {
                externalJars.add( tok.nextToken().trim() );
            }
        }

        registerPlugins();

        //  The default packages are always added.
        searchPath.add( DEFAULT_PACKAGE );
        searchPath.add( DEFAULT_FORMS_PACKAGE );

        pluginPattern = Pattern.compile( PLUGIN_INSERT_PATTERN );
    }

    /** {@inheritDoc} */
    @Override
    public void enablePlugins( final boolean enabled ) {
        pluginsEnabled = enabled;
    }

    /** {@inheritDoc} */
    @Override
    public boolean pluginsEnabled() {
        return pluginsEnabled;
    }

    /** {@inheritDoc} */
    @Override
    public Pattern getPluginPattern() {
		return pluginPattern;
	}

	/**
     *  Attempts to locate a plugin class from the class path set in the property file.
     *
     *  @param classname Either a fully fledged class name, or just the name of the file (that is, "com.wikantik.plugin.Counter" or just plain "Counter").
     *  @return A found class.
     *  @throws ClassNotFoundException if no such class exists.
     */
    private Class< ? > findPluginClass( final String classname ) throws ClassNotFoundException {
        return ClassUtil.findClass( searchPath, externalJars, classname );
    }

    /** Outputs an HTML-formatted version of a stack trace. */
    private String stackTrace( final Map<String,String> params, final Throwable t ) {
        final Element div = XhtmlUtil.element( XHTML.div, "Plugin execution failed, stack trace follows:" );
        div.setAttribute( XHTML.ATTR_class, "debug" );

        final StringWriter out = new StringWriter();
        t.printStackTrace( new PrintWriter( out ) );
        div.addContent( XhtmlUtil.element( XHTML.pre, out.toString() ) );
        div.addContent( XhtmlUtil.element( XHTML.b, "Parameters to the plugin" ) );

        final Element list = XhtmlUtil.element( XHTML.ul );
        for( final Map.Entry< String, String > e : params.entrySet() ) {
            final String key = e.getKey();
            list.addContent( XhtmlUtil.element( XHTML.li, key + "'='" + e.getValue() ) );
        }
        div.addContent( list );
        return XhtmlUtil.serialize( div );
    }

    /** {@inheritDoc} */
    @Override
    @SuppressWarnings( "PMD.AvoidCatchingThrowable" ) // Plugins are third-party code; we must not let Errors propagate and tear down the wiki.
    public String execute( final Context context, final String classname, final Map< String, String > params ) throws PluginException {
        if( !pluginsEnabled ) {
            return "";
        }

        final ResourceBundle rb = Preferences.getBundle( context, Plugin.CORE_PLUGINS_RESOURCEBUNDLE );
        // debug=true is a page-content-controlled parameter — any editor can set it on any
        // plugin invocation. Without an admin check here, that would let a page author force
        // every viewer (including anonymous ones) to see the raw server-side stack trace
        // (internal class/package names, etc.) for any exception the plugin throws. Only
        // render it for a viewer who already has AllPermission.
        final boolean debug = TextUtil.isPositive( params.get( PARAM_DEBUG ) ) && context.hasAdminPermissions();
        try {
            //   Create...
            final Plugin plugin = newWikiPlugin( classname, rb );
            if( plugin == null ) {
                return "Plugin '" + classname + "' not compatible with this version of JSPWiki";
            }

            //  ...and launch. Output rendered from markdown is another parse, numbered from 0 on its own: its block
            //  ordinals would name the blocks of the page it is spliced into, so they go (its ^id anchors stay).
            try {
                return BlockIdAttributeProvider.withoutOrdinals( plugin.execute( context, params ) );
            } catch( final PluginException e ) {
                if( debug ) {
                    return stackTrace( params, e );
                }

                // Just pass this exception onward.
                throw ( PluginException )e.fillInStackTrace();
            } catch( final Throwable t ) {
                // But all others get captured here.
                LOG.info( "Plugin failed while executing:", t );
                if( debug ) {
                    return stackTrace( params, t );
                }

                throw new PluginException( rb.getString( "plugin.error.failed" ), t );
            }

        } catch( final ClassCastException e ) {
            throw new PluginException( MessageFormat.format( rb.getString( "plugin.error.notawikiplugin" ), classname ), e );
        }
    }

    /** {@inheritDoc} */
    @Override
    public Map< String, String > parseArgs( final String argstring ) throws IOException {
        return parseArgString( argstring );
    }

    /**
     * The plugin argument parser, usable without a manager instance: alternate words are
     * parameter and value, single quotes group, an empty line starts the body.
     *
     * @param argstring the text after the plugin name; {@code null} yields an empty map
     * @return the parsed parameters
     * @throws IOException if the argument text cannot be read
     */
    @SuppressWarnings( "PMD.CloseResource" ) // StringReader wraps an in-memory string; no resource to release.
    public static Map< String, String > parseArgString( final String argstring ) throws IOException {
        final Map< String, String > arglist = new HashMap<>();
        //  Protection against funny users.
        if( argstring == null ) {
            return arglist;
        }

        arglist.put( PARAM_CMDLINE, argstring );
        final StringReader in = new StringReader( argstring );
        final StreamTokenizer tok = new StreamTokenizer( in );
        tok.eolIsSignificant( true );

        String param = null;
        String value;
        boolean potentialEmptyLine = false;
        boolean quit = false;
        while( !quit ) {
            final String s;
            final int type = tok.nextToken();

            switch( type ) {
            case StreamTokenizer.TT_EOF:
                quit = true;
                s = null;
                break;

            case StreamTokenizer.TT_WORD:
                s = tok.sval;
                potentialEmptyLine = false;
                break;

            case StreamTokenizer.TT_EOL:
                quit = potentialEmptyLine;
                potentialEmptyLine = true;
                s = null;
                break;

            case StreamTokenizer.TT_NUMBER:
                s = Integer.toString( ( int )tok.nval );
                potentialEmptyLine = false;
                break;

            case '\'':
                s = tok.sval;
                break;

            default:
                s = null;
            }

            //  Assume that alternate words on the line are parameter and value, respectively.
            if( s != null ) {
                if( param == null ) {
                    param = s;
                } else {
                    value = s;
                    arglist.put( param, value );
                    param = null;
                }
            }
        }

        //  Now, we'll check the body.
        if( potentialEmptyLine ) {
            final StringWriter out = new StringWriter();
            FileUtil.copyContents( in, out );
            final String bodyContent = out.toString();
            if( bodyContent != null ) {
                arglist.put( PARAM_BODY, bodyContent );
            }
        }

        return arglist;
    }

    /** {@inheritDoc} */
    @Override
    public String execute( final Context context, final String commandline ) throws PluginException {
        if( !pluginsEnabled ) {
            return "";
        }

        final ResourceBundle rb = Preferences.getBundle( context, Plugin.CORE_PLUGINS_RESOURCEBUNDLE );
        final Matcher matcher = pluginPattern.matcher( commandline );

        try {
            if( matcher.find() ) {
                final String plugin = matcher.group( 2 );
                final int endIndex = commandline.length() - ( commandline.charAt( commandline.length() - 1 ) == '}' ? 1 : 0 );
                final String args = commandline.substring( matcher.end(), endIndex );
                final Map< String, String > arglist = parseArgs( args );
                return execute( context, plugin, arglist );
            }
        } catch( final NoSuchElementException e ) {
            final String msg =  "Missing parameter in plugin definition: " + commandline;
            LOG.warn( msg, e );
            throw new PluginException( MessageFormat.format( rb.getString( "plugin.error.missingparameter" ), commandline ), e );
        } catch( final IOException e ) {
            final String msg = "Zyrf.  Problems with parsing arguments: " + commandline;
            LOG.warn( msg, e );
            throw new PluginException( MessageFormat.format( rb.getString( "plugin.error.parsingarguments" ), commandline ), e );
        }

        // A failed plugin request leaves the original command line visible in the output.
        return commandline;
    }

    /** Register a plugin. */
    private void registerPlugin( final WikiPluginInfo pluginClass ) {
        String name;

        // Register the plugin with the className without the package-part
        name = pluginClass.getName();
        if( name != null ) {
            LOG.debug( "Registering plugin [name]: {}", name );
            pluginClassMap.put( name, pluginClass );
        }

        // Register the plugin with a short convenient name.
        name = pluginClass.getAlias();
        if( name != null ) {
            LOG.debug( "Registering plugin [shortName]: {}", name );
            pluginClassMap.put( name, pluginClass );
        }

        // Register the plugin with the className with the package-part
        name = pluginClass.getClassName();
        if( name != null ) {
            LOG.debug( "Registering plugin [className]: {}", name );
            pluginClassMap.put( name, pluginClass );
        }

        pluginClass.initializePlugin( pluginClass, engine, searchPath, externalJars );
    }

    private void registerPlugins() {
        // Register all plugins which have created a resource containing its properties.
        LOG.info( "Registering plugins" );
        final List< Element > plugins = XmlUtil.parse( PLUGIN_RESOURCE_LOCATION, "/modules/plugin" );

        // Get all resources of all plugins.
        for( final Element pluginEl : plugins ) {
            final String className = pluginEl.getAttributeValue( "class" );
            final WikiPluginInfo pluginInfo = WikiPluginInfo.newInstance( className, pluginEl ,searchPath, externalJars );
            if( pluginInfo != null ) {
                registerPlugin( pluginInfo );
            }
        }
    }

    /**
     *  Contains information about a bunch of plugins.
     */
    public static final class WikiPluginInfo extends WikiModuleInfo {

        private String    className;
        private String    alias;
        private String    ajaxAlias;
        private Class< Plugin >  clazz;

        private boolean initialized;

        /**
         *  Creates a new plugin info object which can be used to access a plugin.
         *
         *  @param className Either a fully qualified class name, or a "short" name which is then checked against the internal list of plugin packages.
         *  @param el A JDOM Element containing the information about this class.
         *  @param searchPath A List of Strings, containing different package names.
         *  @param externalJars the list of external jars to search
         *  @return A WikiPluginInfo object.
         */
        static WikiPluginInfo newInstance( final String className, final Element el, final List<String> searchPath, final List<String> externalJars ) {
            if( className == null || className.isEmpty() ) {
                return null;
            }

            final WikiPluginInfo info = new WikiPluginInfo( className );
            info.initializeFromXML( el );
            return info;
        }

        /**
         *  Initializes a plugin, if it has not yet been initialized.
         *
         *  @param engine The Engine
         *  @param searchPath A List of Strings, containing different package names.
         *  @param externalJars the list of external jars to search
         */
        void initializePlugin( final WikiPluginInfo info, final Engine engine , final List<String> searchPath, final List<String> externalJars) {
            if( !initialized ) {
                // This makes sure we only try once per class, even if init fails.
                initialized = true;

                try {
                    final Plugin plugin = newPluginInstance(searchPath, externalJars);
                    if( plugin instanceof InitializablePlugin ip ) {
                        ip.initialize( engine );
                    }
                } catch( final Exception e ) {
                    LOG.debug( "Cannot initialize plugin {}: {}", className, e.getMessage() );
                }
            }
        }

        /**
         *  {@inheritDoc}
         */
        @Override
        protected void initializeFromXML( final Element el ) {
            super.initializeFromXML( el );
            alias = el.getChildText( "alias" );
            ajaxAlias = el.getChildText( "ajaxAlias" );
        }

        /**
         *  Create a new WikiPluginInfo based on the Class information.
         *
         *  @param clazz The class to check
         *  @return A WikiPluginInfo instance
         */
        static WikiPluginInfo newInstance( final Class< ? > clazz ) {
        	return new WikiPluginInfo( clazz.getName() );
        }

        private WikiPluginInfo( final String className ) {
            super( className );
            setClassName( className );
        }

        private void setClassName( final String fullClassName ) {
            name = ClassUtils.getShortClassName( fullClassName );
            className = fullClassName;
        }

        /**
         *  Returns the full class name of this object.
         *  @return The full class name of the object.
         */
        public String getClassName() {
            return className;
        }

        /**
         *  Returns the alias name for this object.
         *  @return An alias name for the plugin.
         */
        public String getAlias() {
            return alias;
        }

        /**
         *  Returns the ajax alias name for this object.
         *  @return An ajax alias name for the plugin.
         */
        public String getAjaxAlias() {
            return ajaxAlias;
        }

        /**
         *  Creates a new plugin instance.
         *
         *  @param searchPath A List of Strings, containing different package names.
         *  @param externalJars the list of external jars to search
         *  @return A new plugin.
         *  @throws ClassNotFoundException If the class declared was not found.
         *  @throws InstantiationException If the class cannot be instantiated-
         *  @throws IllegalAccessException If the class cannot be accessed.
         */

        public Plugin newPluginInstance( final List< String > searchPath, final List< String > externalJars) throws ReflectiveOperationException {
            if( clazz == null ) {
                clazz = ClassUtil.findClass( searchPath, externalJars ,className );
            }

            return ClassUtil.buildInstance( clazz );
        }

        /**
         *  Returns a text for IncludeResources.
         *
         *  @param type Either "script" or "stylesheet"
         *  @return Text, or an empty string, if there is nothing to be included.
         */
        public String getIncludeText( final String type ) {
            try {
                if( "script".equals( type ) ) {
                    return getScriptText();
                } else if( "stylesheet".equals( type ) ) {
                    return getStylesheetText();
                }
            } catch( final Exception ex ) {
                LOG.warn( "Could not produce include text of type '{}'", type, ex );
                // We want to fail gracefully here
                return ex.getMessage();
            }

            return null;
        }

        private String getScriptText() throws IOException {
            if( scriptText != null ) {
                return scriptText;
            }

            if( scriptLocation == null ) {
                return "";
            }

            try {
                scriptText = getTextResource(scriptLocation);
            } catch( final IOException ex ) {
                // Only throw this exception once!
                scriptText = "";
                throw ex;
            }

            return scriptText;
        }

        private String getStylesheetText() throws IOException {
            if( stylesheetText != null ) {
                return stylesheetText;
            }

            if( stylesheetLocation == null ) {
                return "";
            }

            try {
                stylesheetText = getTextResource(stylesheetLocation);
            } catch( final IOException ex ) {
                // Only throw this exception once!
                stylesheetText = "";
                throw ex;
            }

            return stylesheetText;
        }

        /**
         *  Returns a string suitable for debugging.  Don't assume that the format would stay the same.
         *
         *  @return Something human-readable
         */
        @Override
        public String toString() {
            return "Plugin :[name=" + name + "][className=" + className + "]";
        }

    } // WikiPluginClass

    /**
     *  {@inheritDoc}
     */
    @Override
    public Collection< WikiModuleInfo > modules() {
        return modules( pluginClassMap.values().iterator() );
    }

    /**
     *  {@inheritDoc}
     */
    @Override
    public WikiPluginInfo getModuleInfo( final String moduleName) {
        return pluginClassMap.get(moduleName);
    }

    /**
     * Creates a {@link Plugin}.
     *
     * @param pluginName plugin's classname
     * @param rb {@link ResourceBundle} with i18ned text for exceptions.
     * @return a {@link Plugin}.
     * @throws PluginException if there is a problem building the {@link Plugin}.
     */
    @Override
    public Plugin newWikiPlugin( final String pluginName, final ResourceBundle rb ) throws PluginException {
        Plugin plugin = null;
        WikiPluginInfo pluginInfo = pluginClassMap.get( pluginName );
        try {
            if( pluginInfo == null ) {
                final Class< ? > clazz = findPluginClass( pluginName );
                // SECURITY: the plugin NAME comes verbatim from page markup
                // ([{ClassName ...}]), which any editor controls. Reject a class
                // that is not actually a Plugin BEFORE it is instantiated — class
                // initialisation (<clinit>) and the constructor run only at
                // instantiation, so rejecting here means an arbitrary class named in
                // page content is never initialised or constructed. Report it exactly
                // like a missing plugin so a loadable non-plugin class is not an
                // existence/version oracle over the whole webapp classpath.
                if( !Plugin.class.isAssignableFrom( clazz ) ) {
                    LOG.warn( "Refused a non-plugin class named in wiki markup: {}", pluginName );
                    throw new PluginException( MessageFormat.format( rb.getString( "plugin.error.couldnotfind" ), pluginName ) );
                }
                pluginInfo = WikiPluginInfo.newInstance( clazz );
                registerPlugin( pluginInfo );
            }

            if( !checkCompatibility( pluginInfo ) ) {
                final String msg = "Plugin '" + pluginInfo.getName() + "' not compatible with this version of JSPWiki";
                LOG.info( msg );
            } else {
                plugin = pluginInfo.newPluginInstance(searchPath, externalJars);
            }
        } catch( final ClassNotFoundException e ) {
            throw new PluginException( MessageFormat.format( rb.getString( "plugin.error.couldnotfind" ), pluginName ), e );
        } catch( final InstantiationException e ) {
            throw new PluginException( MessageFormat.format( rb.getString( "plugin.error.cannotinstantiate" ), pluginName ), e );
        } catch( final IllegalAccessException e ) {
            throw new PluginException( MessageFormat.format( rb.getString( "plugin.error.notallowed" ), pluginName ), e );
        } catch( final Exception e ) {
            throw new PluginException( MessageFormat.format( rb.getString( "plugin.error.instantationfailed" ), pluginName ), e );
        }
        return plugin;
    }

}
