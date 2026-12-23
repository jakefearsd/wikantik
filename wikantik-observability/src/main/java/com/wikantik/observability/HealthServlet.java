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
package com.wikantik.observability;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.wikantik.ha.HaRuntime;
import com.wikantik.ha.Readiness;
import com.wikantik.http.mvc.HttpController;
import com.wikantik.observability.health.HealthCheck;
import com.wikantik.observability.health.HealthResult;
import com.wikantik.observability.health.HealthStatus;

import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Health check endpoint that reports the status of all registered health checks.
 * Returns HTTP 200 when all checks pass (or are only DEGRADED), HTTP 503 when any check is DOWN.
 *
 * <p>The body is {@code {"status": <worst status>, "checks": {<check name>: {"status", "responseTimeMs"
 * (omitted when negative), ...detail}}}}; monitoring reads it, so keep the shape stable. In HA lease mode
 * {@code /api/health/ready} instead answers {@code {"role": ...}}, 200 only when this container is ready.</p>
 *
 * <p>Health check instances are stored in the ServletContext by
 * {@link ObservabilityLifecycleExtension} under the key {@value #HEALTH_CHECKS_ATTR}.</p>
 */
@RestController
@RequestMapping( { "/api/health", "/api/health/ready" } )
public class HealthServlet extends HttpController {

    static final String HEALTH_CHECKS_ATTR = "com.wikantik.observability.healthChecks";

    private static final String READY_PATH = "/api/health/ready";

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private final ServletContext servletContext;

    public HealthServlet( final ServletContext servletContext ) {
        this.servletContext = servletContext;
    }

    @GetMapping
    protected void doGet( final HttpServletRequest request, final HttpServletResponse response ) throws IOException {
        response.setContentType( "application/json" );
        response.setCharacterEncoding( "UTF-8" );

        // Lease mode: /api/health/ready is 200 only on the active container that is not leaving and whose readiness no
        // planned handover withdrew (Readiness.of); a fenced active (past its lease deadline) stays ready so reads go on
        // while its write guard refuses writes. Single mode answers as /api/health.
        final HaRuntime ha = HaRuntime.current();
        if ( ha.leaseMode() && READY_PATH.equals( request.getServletPath() ) ) {
            final Readiness readiness = Readiness.of( ha.machine() );
            response.setStatus( readiness.ready()
                    ? HttpServletResponse.SC_OK : HttpServletResponse.SC_SERVICE_UNAVAILABLE );
            response.getWriter().write( "{\"role\":\"" + readiness.role() + "\"}" );
            return;
        }

        @SuppressWarnings( "unchecked" )
        final List<HealthCheck> checks = (List<HealthCheck>) servletContext.getAttribute( HEALTH_CHECKS_ATTR );

        if ( checks == null || checks.isEmpty() ) {
            response.setStatus( HttpServletResponse.SC_SERVICE_UNAVAILABLE );
            response.getWriter().write( GSON.toJson( Map.of(
                    "status", HealthStatus.DOWN.name(),
                    "checks", Map.of(),
                    "error", "No health checks registered — engine may not have started"
            ) ) );
            return;
        }

        final Map<String, Object> checksMap = new LinkedHashMap<>();
        HealthStatus overall = HealthStatus.UP;

        for ( final HealthCheck check : checks ) {
            final HealthResult result = check.check();
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put( "status", result.status().name() );
            if ( result.responseTimeMs() >= 0 ) {
                entry.put( "responseTimeMs", result.responseTimeMs() );
            }
            if ( !result.detail().isEmpty() ) {
                entry.putAll( result.detail() );
            }
            checksMap.put( check.name(), entry );

            if ( result.status() == HealthStatus.DOWN ) {
                overall = HealthStatus.DOWN;
            } else if ( result.status() == HealthStatus.DEGRADED && overall == HealthStatus.UP ) {
                overall = HealthStatus.DEGRADED;
            }
        }

        final Map<String, Object> body = new LinkedHashMap<>();
        body.put( "status", overall.name() );
        body.put( "checks", checksMap );

        response.setStatus( overall == HealthStatus.DOWN
                ? HttpServletResponse.SC_SERVICE_UNAVAILABLE
                : HttpServletResponse.SC_OK );
        response.getWriter().write( GSON.toJson( body ) );
    }

}
