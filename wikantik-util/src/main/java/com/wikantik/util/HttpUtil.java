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

import org.apache.commons.lang3.StringUtils;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import org.apache.commons.net.util.SubnetUtils;


/**
 *  Contains useful utilities for some common HTTP tasks.
 *
 *  @since 2.1.61.
 */
public final class HttpUtil {

    /** Private constructor to prevent direct instantiation. */
    private HttpUtil() {
    }
    
    /**
     * returns the remote address by looking into {@code x-forwarded-for} header or, if unavailable, 
     * into {@link HttpServletRequest#getRemoteAddr()}. With a comma-separated {@code X-Forwarded-For} the first
     * (client-most) entry is used. The header is taken at face value, so it is only as trustworthy as the proxy
     * in front of the wiki; do not use the result for access control unless that proxy overwrites the header.
     * 
     * @param req http request
     * @return remote address associated to the request.
     */
    public static String getRemoteAddress( final HttpServletRequest req ) {
        String realIP = StringUtils.isNotEmpty ( req.getHeader( "X-Forwarded-For" ) ) ? req.getHeader( "X-Forwarded-For" ) :
                                                                                          req.getRemoteAddr();
        // can be a comma-separated list of IPs
        if( realIP.contains( "," ) ) {
            realIP = realIP.substring( 0, realIP.indexOf( ',' ) ).trim();
        }

        return realIP;
	
    }

    /**
     * Returns whether or not the IP address of the request equals a given IP,
     * or is in a given IP range
     *
     * @param req http request
     * @param ipOrRange IP address (compared as text) or, when it contains a {@code /}, a CIDR range such as {@code 10.0.0.0/8}
     * @since 3.0.0
     * @return {@code true} if the request's {@linkplain #getRemoteAddress remote address} equals or lies within {@code ipOrRange}
     */
    public static boolean ipIsInRange(final HttpServletRequest req, final String ipOrRange) {
        String requestIP = getRemoteAddress(req);
        if (ipOrRange.contains("/")) {
            SubnetUtils subnet = new SubnetUtils(ipOrRange);
            SubnetUtils.SubnetInfo subnetInfo = subnet.getInfo();
            return subnetInfo.isInRange(requestIP);
        } else {
            return requestIP.equals(ipOrRange);
        }
    }

    /**
     *  Attempts to retrieve the given cookie value from the request. Returns the string value (which may or may not be decoded
     *  correctly, depending on browser!), or null if the cookie is not found. The algorithm will automatically trim leading
     *  and trailing double quotes, if found.
     *
     *  @param request The current request
     *  @param cookieName The name of the cookie to fetch.
     *  @return Value of the cookie, or null, if there is no such cookie.
     */
    public static String retrieveCookieValue( final HttpServletRequest request, final String cookieName ) {
        final Cookie[] cookies = request.getCookies();
        if( cookies != null ) {
            for( final Cookie cookie : cookies ) {
                if( cookie.getName().equals( cookieName ) ) {
                    String value = cookie.getValue();
                    if( value == null || value.isEmpty() ) {
                        return null;
                    }
                    if( value.charAt( 0 ) == '"' && value.charAt( value.length() - 1 ) == '"' ) {
                        value = value.substring( 1, value.length() - 1 );
                    }
                    return value;
                }
            }
        }

        return null;
    }

    /**
     *  Creates an ETag based on page information. An ETag is unique to each page and version, so it can be used to check if the page has
     *  changed. Do not assume that the ETag is in any particular format.
     *
     *  @param pageName  The page name for which the ETag should be created.
     *  @param lastModified  The page last modified date for which the ETag should be created.
     *  @return A String depiction of an ETag.
     */
    public static String createETag( final String pageName, final Date lastModified ) {
        return ConditionalGet.createETag( pageName, lastModified );
    }

    /**
     *  If returns true, then should return a 304 (HTTP_NOT_MODIFIED)
     *
     *  @param req the HTTP request
     *  @param pageName the wiki page name to check for
     *  @param lastModified the last modified date of the wiki page to check for
     *  @return the result of the check
     */
    public static boolean checkFor304( final HttpServletRequest req, final String pageName, final Date lastModified ) {
        return ConditionalGet.checkFor304( req, pageName, lastModified );
    }

    /**
     * Attempts to form a valid URI based on the string given.  Currently it can guess email addresses (mailto:).  If nothing else is given,
     * it assumes it to be an http:// url.
     * 
     * @param uri  URI to take a poke at
     * @return Possibly a valid URI
     * @since 2.2.8
     */
    public static String guessValidURI( String uri ) {
        if( uri.indexOf( '@' ) != -1 ) {
            if( !uri.startsWith( "mailto:" ) ) {
                // Assume this is an email address
                uri = "mailto:" + uri;
            }
        } else if( notBeginningWithHttpOrHttps( uri ) ) {
            uri = "http://" + uri;
        }
        
        return uri;
    }

	static boolean notBeginningWithHttpOrHttps( final String uri ) {
		return !uri.isEmpty() && !( uri.startsWith("http://" ) || uri.startsWith( "https://" ) );
	}

    /**
     *  Returns the query string (the portion after the question mark), re-decoded from the container's ISO-8859-1
     *  reading into {@code contentEncoding}, with the {@code page=...} parameter removed.
     *
     *  @param request The HTTP request to parse; {@code null} gives an empty string.
     *  @param contentEncoding The charset the query string was actually sent in.
     *  @return The query string; {@code null} if the request has none (an empty string only for a {@code null} request).
     *  @since 2.1.3 (method moved from WikiEngine on 2.11.0.M6)
     */
    public static String safeGetQueryString( final HttpServletRequest request, final Charset contentEncoding ) {
        if( request == null ) {
            return "";
        }

        String res = request.getQueryString();
        if( res != null ) {
            res = new String( res.getBytes( StandardCharsets.ISO_8859_1 ), contentEncoding );

            //
            // Ensure that the 'page=xyz' attribute is removed
            // This routine also strips the page parameter from the query string.
            //
            final int pos1 = res.indexOf( "page=" );
            if( pos1 >= 0 ) {
                final StringBuilder tmpRes = new StringBuilder( res.substring( 0, pos1 ) );
                final int pos2 = res.indexOf( '&', pos1 ) + 1;
                if( ( pos2 > 0 ) && ( pos2 < res.length() ) ) {
                    tmpRes.append( res.substring( pos2 ) );
                }
                res = tmpRes.toString();
            }
        }

        return res;
    }

    /**
     * Verifies whether a String represents an IPv4 address. The algorithm is extremely efficient and does not allocate any objects.
     *
     * @param name the address to test
     * @return the result
     */
    public static boolean isIPV4Address( final String name ) {
        return Ipv4Address.isIPV4Address( name );
    }

    /** Expires the named cookie on the client: an empty, immediately-expiring, HttpOnly, Secure, SameSite=Strict cookie. */
    public static void clearCookie( final HttpServletResponse response, final String cookieName ) {
        final Cookie cookie = new Cookie( cookieName, "" );
        cookie.setMaxAge( 0 );
        cookie.setHttpOnly( true );
        cookie.setSecure( true );
        cookie.setAttribute( "SameSite", "Strict" );
        response.addCookie( cookie );
    }

    /**
     * Generates an absolute URL based on the given HttpServletRequest and a relative URL.
     * This method takes into account various headers like X-Forwarded-Host, X-Forwarded-Proto,
     * and X-Forwarded-Server to construct the absolute URL.
     *
     * @param request The HttpServletRequest object, used to obtain scheme, server name, and port.
     * @param relativeUrl The relative URL to be appended to the base URL. Can be null.
     * @return The absolute URL as a String.
     * @since 2.12.2
     */
    public static String getAbsoluteUrl(final HttpServletRequest request, final String relativeUrl) {
        return AbsoluteUrl.getAbsoluteUrl( request, relativeUrl );
    }

    /**
     * Generate an absolute URL based solely on the given HttpServletRequest.
     * This is a convenience method that calls {@link #getAbsoluteUrl(HttpServletRequest, String)}
     * with a null relative URL.
     *
     * @param request The HttpServletRequest object, used to obtain scheme, server name, and port.
     * @return The absolute URL as a String.
     * @see #getAbsoluteUrl(HttpServletRequest, String)
     * @since 2.12.2
     */
    public static String getAbsoluteUrl(final HttpServletRequest request) {
        return getAbsoluteUrl(request, null);
    }

}
