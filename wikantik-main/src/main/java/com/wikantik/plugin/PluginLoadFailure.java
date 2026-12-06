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

import com.wikantik.api.exceptions.PluginException;

import java.text.MessageFormat;
import java.util.ResourceBundle;

/**
 * Chooses the localized message for a plugin that could not be located or instantiated, so
 * {@link DefaultPluginManager#newWikiPlugin} has a single catch. Any other failure, including a
 * {@link PluginException} raised while loading, gets the generic "instantiation failed" message.
 */
final class PluginLoadFailure {

    private PluginLoadFailure() {
    }

    /**
     * @param cause      what went wrong while loading the plugin
     * @param pluginName the plugin name as written in the page
     * @param rb         bundle with the {@code plugin.error.*} messages
     * @return the exception to throw, carrying {@code cause}
     */
    static PluginException translate( final Exception cause, final String pluginName, final ResourceBundle rb ) {
        final String key;
        if( cause instanceof ClassNotFoundException ) {
            key = "plugin.error.couldnotfind";
        } else if( cause instanceof InstantiationException ) {
            key = "plugin.error.cannotinstantiate";
        } else if( cause instanceof IllegalAccessException ) {
            key = "plugin.error.notallowed";
        } else {
            key = "plugin.error.instantationfailed";
        }
        return new PluginException( MessageFormat.format( rb.getString( key ), pluginName ), cause );
    }
}
