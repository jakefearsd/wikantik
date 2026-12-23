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
package com.wikantik.war;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.wikantik.boot.SecurityPositions;
import com.wikantik.http.mvc.ControllerDispatcher;
import jakarta.servlet.MultipartConfigElement;
import jakarta.servlet.ServletContext;
import org.apache.catalina.Container;
import org.apache.catalina.Wrapper;
import org.apache.catalina.core.StandardContext;
import org.apache.tomcat.util.descriptor.web.FilterDef;
import org.apache.tomcat.util.descriptor.web.FilterMap;
import org.springframework.context.ApplicationContext;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.support.WebApplicationContextUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * What the container is told to run: listeners, filters in chain order, servlets, error pages and session settings.
 * Spring Security's filters are listed as the filters in their chains.
 * Read either from a started container or from the checked-in JSON inventory.
 */
record ContainerSurface( List< String > listeners, List< Filter > filters, List< Servlet > servlets,
                         List< ErrorPage > errorPages, Session session ) {

    static final Path INVENTORY = Path.of( "src", "main", "surface", "container-surface.json" );

    /** @param chain the container's filter that this one is part of, or null when the container runs it itself */
    record Filter( String name, String className, String chain, boolean async, Map< String, String > initParams, List< String > patterns ) { }

    record Servlet( String name, String className, boolean async, Integer loadOnStartup, Long maxFileSize,
                    Long maxRequestSize, Map< String, String > initParams, List< String > patterns ) { }

    record ErrorPage( int code, String location ) { }

    record Session( int timeoutMinutes, boolean httpOnly, List< String > trackingModes ) { }

    Filter filter( final String name ) {
        return filters.stream().filter( f -> f.name().equals( name ) ).findFirst().orElse( null );
    }

    Servlet servlet( final String name ) {
        return servlets.stream().filter( s -> s.name().equals( name ) ).findFirst().orElse( null );
    }

    // ---- Tomcat

    /** What has been registered with a Tomcat context, apart from the default servlet that Tomcat itself brings. */
    static ContainerSurface of( final StandardContext context, final ServletContext servletContext ) {
        final List< Filter > filters = new ArrayList<>();
        for ( final FilterMap mapping : context.findFilterMaps() ) {
            final FilterDef filter = context.findFilterDef( mapping.getFilterName() );
            if ( mapping.getDispatcherMapping() != FilterMap.REQUEST ) {
                throw new IllegalStateException( filter.getFilterName() + " runs on more than requests: the inventory cannot express that" );
            }
            final boolean async = "true".equals( filter.getAsyncSupported() );
            final List< String > patterns = List.of( mapping.getURLPatterns() );
            final List< SecurityPositions.Listed > chained = SecurityPositions.of( filter.getFilter() );
            if ( chained.isEmpty() ) {
                filters.add( new Filter( filter.getFilterName(), filter.getFilterClass(), null, async, filter.getParameterMap(), patterns ) );
            } else if ( !async || !patterns.equals( List.of( "/*" ) ) ) {
                throw new IllegalStateException( filter.getFilterName() + " must see every request, asynchronous or not, to pick a chain" );
            }
            chained.forEach( f -> filters.add( new Filter( f.name(), f.className(), filter.getFilterName(), f.async(), f.parameters(), f.patterns() ) ) );
        }
        final List< Servlet > servlets = new ArrayList<>();
        final Map< String, String > controllers = controllers( servletContext );
        for ( final Container child : context.findChildren() ) {
            final Wrapper servlet = ( Wrapper ) child;
            if ( "default".equals( servlet.getName() ) ) {
                continue;
            }
            final Map< String, String > initParams = new LinkedHashMap<>();
            for ( final String name : servlet.findInitParameters() ) {
                initParams.put( name, servlet.findInitParameter( name ) );
            }
            final MultipartConfigElement multipart = servlet.getMultipartConfigElement();
            byController( servlet, controllers ).forEach( ( owner, patterns ) -> servlets.add( new Servlet(
                    owner.substring( owner.lastIndexOf( '.' ) + 1 ), owner, servlet.isAsyncSupported(),
                    servlet.getLoadOnStartup() < 0 ? null : servlet.getLoadOnStartup(),
                    multipart == null ? null : multipart.getMaxFileSize(), multipart == null ? null : multipart.getMaxRequestSize(),
                    initParams, patterns ) ) );
        }
        final List< ErrorPage > errorPages = Stream.of( context.findErrorPages() )
                .map( p -> new ErrorPage( p.getErrorCode(), p.getLocation() ) ).toList();
        return new ContainerSurface( List.of( context.findApplicationListeners() ), filters, servlets, errorPages,
                new Session( context.getSessionTimeout(), context.getUseHttpOnly(),
                        servletContext.getEffectiveSessionTrackingModes().stream().map( Enum::name ).toList() ) );
    }

    /** The class of the controller for each url-pattern, as the controllers of the application declare them. */
    private static Map< String, String > controllers( final ServletContext servletContext ) {
        final ApplicationContext application = WebApplicationContextUtils.getRequiredWebApplicationContext( servletContext );
        final Map< String, String > out = new LinkedHashMap<>();
        for ( final String name : application.getBeanNamesForAnnotation( RestController.class ) ) {
            final Class< ? > type = application.getType( name, false );
            for ( final String path : type.getAnnotation( RequestMapping.class ).value() ) {
                final String other = out.put( path.replaceFirst( "/\\*\\*$", "/*" ), type.getName() );
                if ( other != null ) {
                    throw new IllegalStateException( type.getName() + " and " + other + " both declare " + path );
                }
            }
        }
        return out;
    }

    /**
     * A servlet's url-patterns by the class that answers them: for Spring's dispatcher the controller, so that the
     * inventory has one entry per controller, for any other servlet its own class. A pattern that a dispatcher receives
     * and no controller declares stays with the dispatcher, and so shows up as a difference.
     */
    private static Map< String, List< String > > byController( final Wrapper servlet, final Map< String, String > controllers ) {
        final boolean dispatcher = ControllerDispatcher.class.getName().equals( servlet.getServletClass() );
        final Map< String, List< String > > out = new LinkedHashMap<>();
        for ( final String pattern : servlet.findMappings() ) {
            final String owner = dispatcher ? controllers.getOrDefault( pattern, servlet.getServletClass() ) : servlet.getServletClass();
            out.computeIfAbsent( owner, k -> new ArrayList<>() ).add( pattern );
        }
        return out;
    }

    // ---- JSON

    static ContainerSurface read( final Path json ) throws IOException {
        final JsonObject root = JsonParser.parseString( Files.readString( json, StandardCharsets.UTF_8 ) ).getAsJsonObject();
        final JsonObject session = root.getAsJsonObject( "session" );
        return new ContainerSurface(
                strings( root, "listeners" ),
                objects( root, "filters", f -> new Filter( f.get( "name" ).getAsString(), f.get( "class" ).getAsString(),
                        f.has( "chain" ) ? f.get( "chain" ).getAsString() : null, f.get( "async" ).getAsBoolean(), map( f ), strings( f, "patterns" ) ) ),
                objects( root, "servlets", s -> new Servlet( s.get( "name" ).getAsString(), s.get( "class" ).getAsString(),
                        s.get( "async" ).getAsBoolean(), s.has( "loadOnStartup" ) ? s.get( "loadOnStartup" ).getAsInt() : null,
                        s.has( "maxFileSize" ) ? s.get( "maxFileSize" ).getAsLong() : null,
                        s.has( "maxRequestSize" ) ? s.get( "maxRequestSize" ).getAsLong() : null,
                        map( s ), strings( s, "patterns" ) ) ),
                objects( root, "errorPages", p -> new ErrorPage( p.get( "code" ).getAsInt(), p.get( "location" ).getAsString() ) ),
                new Session( session.get( "timeoutMinutes" ).getAsInt(), session.get( "httpOnly" ).getAsBoolean(),
                        strings( session, "trackingModes" ) ) );
    }

    private static List< String > strings( final JsonObject o, final String key ) {
        return o.getAsJsonArray( key ).asList().stream().map( JsonElement::getAsString ).toList();
    }

    private static < T > List< T > objects( final JsonObject o, final String key, final Function< JsonObject, T > read ) {
        return o.getAsJsonArray( key ).asList().stream().map( e -> read.apply( e.getAsJsonObject() ) ).toList();
    }

    private static Map< String, String > map( final JsonObject o ) {
        final Map< String, String > out = new LinkedHashMap<>();
        o.getAsJsonObject( "initParams" ).entrySet().forEach( e -> out.put( e.getKey(), e.getValue().getAsString() ) );
        return out;
    }

    // ---- comparison

    /** Each way {@code declared} (the container) departs from this inventory, one line apiece; empty when equal. */
    List< String > differences( final ContainerSurface declared ) {
        final List< String > out = new ArrayList<>();
        compare( out, "listeners", true, listeners, declared.listeners, Function.identity(), ( a, b ) -> { } );
        compare( out, "filters", true, filters, declared.filters, Filter::name, ( a, b ) -> {
            field( out, "filter " + a.name(), "class", a.className(), b.className() );
            field( out, "filter " + a.name(), "chain", a.chain(), b.chain() );
            field( out, "filter " + a.name(), "async", a.async(), b.async() );
            field( out, "filter " + a.name(), "initParams", a.initParams(), b.initParams() );
            field( out, "filter " + a.name(), "patterns", a.patterns(), b.patterns() );
        } );
        compare( out, "servlets", false, servlets, declared.servlets, Servlet::name, ( a, b ) -> {
            field( out, "servlet " + a.name(), "class", a.className(), b.className() );
            field( out, "servlet " + a.name(), "async", a.async(), b.async() );
            field( out, "servlet " + a.name(), "loadOnStartup", a.loadOnStartup(), b.loadOnStartup() );
            field( out, "servlet " + a.name(), "maxFileSize", a.maxFileSize(), b.maxFileSize() );
            field( out, "servlet " + a.name(), "maxRequestSize", a.maxRequestSize(), b.maxRequestSize() );
            field( out, "servlet " + a.name(), "initParams", a.initParams(), b.initParams() );
            field( out, "servlet " + a.name(), "patterns", Set.copyOf( a.patterns() ), Set.copyOf( b.patterns() ) );
        } );
        compare( out, "errorPages", false, errorPages, declared.errorPages, p -> String.valueOf( p.code() ),
                ( a, b ) -> field( out, "error page " + a.code(), "location", a.location(), b.location() ) );
        field( out, "session", "settings", session, declared.session );
        return out;
    }

    /** Missing and extra entries by key, then, where order means something, the first place it differs, then their fields. */
    private static < T > void compare( final List< String > out, final String what, final boolean ordered, final List< T > inventory,
                                       final List< T > declared, final Function< T, String > key, final BiConsumer< T, T > fields ) {
        final Map< String, T > a = byKey( inventory, key );
        final Map< String, T > b = byKey( declared, key );
        a.keySet().stream().filter( k -> !b.containsKey( k ) )
                .forEach( k -> out.add( what + ": " + k + " is in the inventory but not in the container" ) );
        b.keySet().stream().filter( k -> !a.containsKey( k ) )
                .forEach( k -> out.add( what + ": " + k + " is in the container but not in the inventory" ) );
        final List< String > inA = a.keySet().stream().filter( b::containsKey ).toList();
        final List< String > inB = b.keySet().stream().filter( a::containsKey ).toList();
        for ( int i = 0; ordered && i < inA.size(); i++ ) {
            if ( !inA.get( i ).equals( inB.get( i ) ) ) {
                out.add( what + ": order differs; the inventory has " + inA.get( i ) + " where the container has " + inB.get( i ) );
                break;
            }
        }
        inA.forEach( k -> fields.accept( a.get( k ), b.get( k ) ) );
    }

    private static < T > Map< String, T > byKey( final List< T > items, final Function< T, String > key ) {
        final Map< String, T > out = new LinkedHashMap<>();
        items.forEach( i -> out.put( key.apply( i ), i ) );
        return out;
    }

    private static void field( final List< String > out, final String owner, final String name, final Object inventory,
                               final Object declared ) {
        if ( !Objects.equals( inventory, declared ) ) {
            out.add( owner + ": " + name + " is " + inventory + " in the inventory, " + declared + " in the container" );
        }
    }
}
