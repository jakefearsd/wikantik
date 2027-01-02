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
package com.wikantik.its;

import com.codeborne.selenide.Selenide;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/**
 * Gives no test the browser of another test class. Selenide keeps one browser per thread, and the methods of a
 * {@code @Execution(CONCURRENT)} class run on any worker thread, so the {@code @BeforeAll} of
 * {@link WithIntegrationTestSetup}, which closes the browser of one thread only, does not reach them: {@code LoginIT}
 * started signed in as the user {@code PageGraphVisualizationIT} had signed in there. Methods of one class on one thread
 * keep their browser.
 */
public class BrowserPerClassExtension implements BeforeAllCallback, BeforeEachCallback {

    private static final ThreadLocal< Class< ? > > USED_BY = new ThreadLocal<>();

    /** Before the class's own {@code @BeforeAll}, which may open a browser its tests go on with. */
    @Override
    public void beforeAll( final ExtensionContext context ) {
        enter( context.getRequiredTestClass(), Selenide::closeWebDriver );
    }

    /** On the thread that runs the test. */
    @Override
    public void beforeEach( final ExtensionContext context ) {
        enter( context.getRequiredTestClass(), Selenide::closeWebDriver );
    }

    static void enter( final Class< ? > testClass, final Runnable closeBrowser ) {
        if( testClass != USED_BY.get() ) {
            closeBrowser.run();
            USED_BY.set( testClass );
        }
    }

    static void forget() {
        USED_BY.remove();
    }
}
