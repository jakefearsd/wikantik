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

import com.wikantik.api.core.Context;
import com.wikantik.api.exceptions.PluginException;
import com.wikantik.api.plugin.Plugin;
import com.wikantik.util.TextUtil;

import java.util.Map;

/**
 * Writes a titled YouTube thumbnail link: {@code [{YouTube id='dQw4w9WgXcQ' title='Intro' start='90'}]()}.
 * The browser upgrades the link to a player on click; without JavaScript it stays a plain link.
 *
 * <p>Parameters: <b>id</b> or <b>url</b> (one required), <b>title</b> (required), <b>start</b> (seconds),
 * <b>uploaded</b> (YYYY-MM-DD, read by the structured-data scan).</p>
 */
public class YouTube implements Plugin {

    @Override
    public String execute( final Context context, final Map< String, String > params ) throws PluginException {
        final YouTubeVideo video;
        try {
            video = YouTubeVideo.fromParams( params );
        } catch( final IllegalArgumentException e ) {
            throw new PluginException( e.getMessage(), e );
        }
        final String href = escape( video.watchUrl() );
        final String title = escape( video.title() );
        return "<figure class=\"wk-youtube\">"
                + "<a class=\"wk-youtube-link\" href=\"" + href + "\" title=\"" + title + "\">"
                + "<img src=\"" + escape( video.thumbnailUrl() ) + "\" alt=\"" + title + "\" width=\"480\" height=\"360\">"
                + "</a>"
                + "<figcaption><a href=\"" + href + "\">" + title + "</a> (YouTube)</figcaption>"
                + "</figure>";
    }

    private static String escape( final String s ) {
        return TextUtil.replaceEntities( s ).replace( "'", "&#39;" );
    }
}
