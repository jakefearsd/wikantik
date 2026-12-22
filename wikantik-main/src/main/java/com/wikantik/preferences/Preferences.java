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
package com.wikantik.preferences;

import org.apache.commons.lang3.LocaleUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.wikantik.core.subsystem.CoreSubsystemBridge;
import com.wikantik.api.core.Context;
import com.wikantik.i18n.InternationalizationManager;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.MissingResourceException;
import java.util.ResourceBundle;
import java.util.TimeZone;


/**
 *  Represents an object which is used to store user preferences.
 */
public class Preferences extends HashMap< String,String > {

    private static final long serialVersionUID = 1L;

    /**
     * The name under which a Preferences object is stored in the HttpSession. Its value is {@value}.
     */
    public static final String SESSIONPREFS = "prefs";

    private static final Logger LOG = LogManager.getLogger( Preferences.class );

    /**
     *  Returns a preference value programmatically.
     *
     *  @param wikiContext the current wiki context
     *  @param name the preference key
     *  @return the preference value, or null if not found
     */
    public static String getPreference( final Context wikiContext, final String name ) {
        final HttpServletRequest request = wikiContext.getHttpRequest();
        if ( request == null ) {
            return null;
        }

        // Never create a session to read preferences: a request without one (anonymous, or a stateless Basic
        // request) has no stored preferences, and rendering must not leave it holding a session.
        final HttpSession session = request.getSession( false );
        final Preferences prefs = session != null ? (Preferences)session.getAttribute( SESSIONPREFS ) : null;
        if( prefs != null ) {
            return prefs.get( name );
        }

        return null;
    }

    /**
     * Get Locale according to user-preference settings or the user browser locale
     *
     * @param context The context to examine.
     * @return a Locale object.
     * @since 2.8
     */
    public static Locale getLocale( final Context context ) {
        Locale loc = null;

        final String langSetting = getPreference( context, "Language" );

        // parse language and construct valid Locale object
        if( langSetting != null ) {
            String country  = "";
            String variant  = "";

            final String[] res = StringUtils.split( langSetting, "-_" );
            final int resLength = res.length;
            if( resLength > 2 ) {
                variant = res[ 2 ];
            }
            if( resLength > 1 ) {
                country = res[ 1 ];
            }
            if( resLength > 0 ) {
                loc = Locale.of( res[ 0 ], country, variant );
            }
        }

        // see if default locale is set server side
        if( loc == null ) {
            final String locale = CoreSubsystemBridge.fromLegacyEngine( context.getEngine() ).properties().asProperties().getProperty( "wikantik.preferences.default-locale" );
            if( locale != null && !locale.isBlank() ) {
                try {
                    loc = LocaleUtils.toLocale( locale );
                } catch( final IllegalArgumentException iae ) {
                    LOG.error( iae.getMessage() );
                }
            }
        }

        // otherwise try to find out the browser's preferred language setting, or use the JVM's default
        if( loc == null ) {
            final HttpServletRequest request = context.getHttpRequest();
            loc = ( request != null ) ? request.getLocale() : Locale.getDefault();
        }

        LOG.debug( "using locale {}", loc.toString() );
        return loc;
    }

    /**
     * Locates the i18n ResourceBundle given.  This method interprets the request locale, and uses that to figure out which language the
     * user wants.
     *
     * @param context {@link Context} holding the user's locale
     * @param bundle  The name of the bundle you are looking for.
     * @return A localized string (or from the default language, if not found)
     * @throws MissingResourceException If the bundle cannot be found
     * @see com.wikantik.i18n.InternationalizationManager
     */
    public static ResourceBundle getBundle( final Context context, final String bundle ) throws MissingResourceException {
        final Locale loc = getLocale( context );
        final InternationalizationManager i18n = com.wikantik.core.subsystem.CoreSubsystemBridge.fromLegacyEngine( context.getEngine() ).i18n();
        return i18n.getBundle( bundle, loc );
    }

    /**
     * Get SimpleTimeFormat according to user browser locale and preferred time formats. If not found, it will revert to whichever format
     * is set for the default.
     *
     * @param context WikiContext to use for rendering.
     * @param tf Which version of the dateformat you are looking for?
     * @return A SimpleTimeFormat object which you can use to render. A DateFormat preference that is not a valid pattern is
     *         ignored in favour of the locale's default; {@code null} only if that default is itself invalid
     * @since 2.8
     */
    public static SimpleDateFormat getDateFormat( final Context context, final TimeFormat tf ) {
        final InternationalizationManager imgr = com.wikantik.core.subsystem.CoreSubsystemBridge.fromLegacyEngine( context.getEngine() ).i18n();
        final Locale clientLocale = getLocale( context );
        final String prefTimeZone = getPreference( context, "TimeZone" );

        LOG.debug("Checking for preferences...");
        final String prefDateFormat = switch( tf ) {
            case DATETIME -> {
                String fmt = getPreference( context, "DateFormat" );
                LOG.debug("Preferences fmt = {}", fmt);
                if( fmt == null ) {
                    fmt = imgr.get( InternationalizationManager.CORE_BUNDLE, clientLocale,"common.datetimeformat" );
                    LOG.debug("Using locale-format = {}", fmt);
                }
                yield fmt;
            }
            case TIME -> imgr.get( "common.timeformat" );
            case DATE -> imgr.get( "common.dateformat" );
        };

        SimpleDateFormat fmt = buildDateFormat( prefDateFormat, clientLocale, prefTimeZone );
        if( fmt == null && tf == TimeFormat.DATETIME && getPreference( context, "DateFormat" ) != null ) {
            // The user's own pattern is unusable: show the locale's default rather than no formatter at all.
            fmt = buildDateFormat( imgr.get( InternationalizationManager.CORE_BUNDLE, clientLocale, "common.datetimeformat" ),
                    clientLocale, prefTimeZone );
        }
        return fmt;
    }

    /** The formatter for {@code pattern}, or {@code null} when it is not a valid date pattern. */
    private static SimpleDateFormat buildDateFormat( final String pattern, final Locale locale, final String timeZone ) {
        try {
            final SimpleDateFormat fmt = new SimpleDateFormat( pattern, locale );
            if( timeZone != null ) {
                fmt.setTimeZone( TimeZone.getTimeZone( timeZone ) );
            }
            return fmt;
        } catch( final Exception e ) {
            // The pattern can come from a user preference; no formatter is the documented result.
            LOG.debug( "Could not build a date formatter from pattern '{}': {}", pattern, e.getMessage() );
            return null;
        }
    }

    /**
     * A simple helper function to render a date based on the user preferences. This is useful for example for all plugins.
     *
     * @param context  The context which is used to get the preferences
     * @param date     The date to render.
     * @param tf       In which format the date should be rendered.
     * @return A ready-rendered date.
     * @since 2.8
     */
    public static String renderDate( final Context context, final Date date, final TimeFormat tf ) {
        final DateFormat df = getDateFormat( context, tf );
        return df.format( date );
    }

    /**
     *  Is used to choose between the different date formats that JSPWiki supports.
     *  <ul>
     *   <li>TIME: A time format, without  date</li>
     *   <li>DATE: A date format, without a time</li>
     *   <li>DATETIME: A date format, with a time</li>
     *  </ul>
     *
     *  @since 2.8
     */
    public enum TimeFormat {
        /** A time format, no date. */
        TIME,

        /** A date format, no time. */
        DATE,

        /** A date+time format. */
        DATETIME
    }

}
