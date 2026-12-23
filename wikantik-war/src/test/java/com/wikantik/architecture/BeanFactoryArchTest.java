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

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import org.springframework.beans.factory.BeanFactory;

import java.util.Set;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * R-6: Spring's bean factory is not a second service locator (R-1 to R-5 are in wikantik-main's
 * {@code DecompositionArchTest}). It stands in this module because this one sees the classes of all the others.
 *
 * <p>{@code getBean} would get around the ban on {@code getManager}, and unlike that it creates what does not exist
 * yet. So a class is given its collaborators and never holds or calls a bean factory or an application context.</p>
 */
@AnalyzeClasses(
    packages = "com.wikantik",
    importOptions = { ImportOption.DoNotIncludeTests.class, NoTestJars.class }
)
class BeanFactoryArchTest {

    /** By name, since not all are public. */
    private static final Set< String > ALLOWED = Set.of(
            // keeps the services (ADR-0013)
            "com.wikantik.core.registry.EngineServiceRegistry",
            // lead a request to its controller; they look up controllers and no service (ADR-0014)
            "com.wikantik.http.mvc.ControllerMapping",
            "com.wikantik.http.mvc.ControllerDispatcher",
            // start the application and hand its context to those two
            "com.wikantik.boot.WikantikApplication",
            "com.wikantik.boot.SpringMvcConfig" );

    private static final DescribedPredicate< JavaClass > ALLOWED_TO = new DescribedPredicate<>( "are allowed to" ) {
        @Override
        public boolean test( final JavaClass type ) {
            return ALLOWED.contains( type.getName().replaceFirst( "\\$.*", "" ) );
        }
    };

    @ArchTest
    static final ArchRule only_these_ask_the_bean_factory =
        noClasses()
            .that( DescribedPredicate.not( ALLOWED_TO ) )
            .should().dependOnClassesThat().areAssignableTo( BeanFactory.class )
            .as( "only " + ALLOWED + " may use a Spring BeanFactory or ApplicationContext — services must receive "
               + "collaborators via constructor injection. See ADR-0013 and ADR-0014." );
}
