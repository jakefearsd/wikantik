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
package com.wikantik.boot;

import com.wikantik.api.core.Engine;
import com.wikantik.api.spi.Wiki;
import jakarta.servlet.ServletContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;

/** Offers the wiki engine to Spring's beans. */
@Configuration( proxyBeanMethods = false )
class EngineConfig {

    /**
     * The engine of this web application. The container's listeners have started it by the time Spring creates its beans,
     * and stop it too, so Spring must not. Lazy, so asking for the container alone does not start a wiki.
     */
    @Lazy
    @Bean( destroyMethod = "" )
    Engine wikiEngine( final ServletContext context ) {
        return Wiki.engine().find( context, null );
    }
}
