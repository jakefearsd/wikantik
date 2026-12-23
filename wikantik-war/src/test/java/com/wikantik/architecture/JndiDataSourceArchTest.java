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
package com.wikantik.architecture;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * Blue/green stage C: every application DataSource lookup must pass through
 * {@code JndiDataSources}, the one place the write guard wraps the pool. A class that calls
 * {@code javax.naming.Context.lookup} itself would hand out an unguarded DataSource.
 *
 * <p>Carve-outs, each a lookup that is not an application DataSource:
 * {@code JDBCPlugin} (page-authored SQL, own lifecycle, see JdbcAccessArchTest),
 * {@code MailUtil} (looks up a javax.mail Session), and {@code DatabaseHealthCheck}
 * (lives in wikantik-observability, which cannot see wikantik-main; runs only {@code SELECT 1}).</p>
 */
@AnalyzeClasses(
    packages = "com.wikantik",
    importOptions = { ImportOption.DoNotIncludeTests.class, WithoutMainTestJar.class }
)
class JndiDataSourceArchTest {

    @ArchTest
    static final ArchRule onlyJndiDataSourcesLooksUpDataSources =
        noClasses()
            .that().doNotHaveFullyQualifiedName( "com.wikantik.auth.JndiDataSources" )
            .and().doNotBelongToAnyOf( com.wikantik.plugin.JDBCPlugin.class,
                    com.wikantik.util.MailUtil.class,
                    com.wikantik.observability.health.DatabaseHealthCheck.class )
            .should().callMethod( javax.naming.Context.class, "lookup", String.class )
            .orShould().callMethod( javax.naming.Context.class, "lookup", javax.naming.Name.class )
            .orShould().callMethod( javax.naming.InitialContext.class, "lookup", String.class )
            .as( "no class outside JndiDataSources (and the JDBCPlugin, MailUtil, DatabaseHealthCheck "
               + "carve-outs) may call javax.naming Context#lookup: use JndiDataSources.lookupOrThrowNaming" );
}
