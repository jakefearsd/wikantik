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
package com.wikantik.rest;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.base.DescribedPredicate.not;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.equivalentTo;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * Every read of work data goes through {@code WorkService}, which is where project visibility is applied. This
 * keeps it that way: only the {@code com.wikantik.work} package (the store and the service) and the one wiring class
 * {@code com.wikantik.work.runtime.WorkWiring} that builds the store may touch {@code WorkStore}, {@code JdbcWorkStore}
 * or the sub-store interfaces ({@code WorkCatalogStore}, {@code WorkRegistryStore}, {@code WorkClaimStore}, {@code WorkCredentialStore}). Not frozen: there are no
 * violations to baseline and none may be added.
 *
 * <p>Classes come from {@link com.wikantik.architecture.ProductionPackageLocations}, not {@code packages =}: the
 * latter walks the whole {@code target/test-classes} root, where other forks' {@code TestEngine} page repositories
 * come and go, and failed on one that vanished mid-scan.</p>
 */
@AnalyzeClasses( locations = com.wikantik.architecture.ProductionPackageLocations.class,
    importOptions = ImportOption.DoNotIncludeTests.class )
class WorkAccessArchTest {

    /**
     * Sweeping lapsed claims is a system task for the internal scheduler. No REST class may call it: a route that
     * did would let any caller trigger expiry on demand.
     */
    @ArchTest
    static final ArchRule no_rest_route_sweeps_expired_claims = noClasses()
        .that( resideInAPackage( "com.wikantik.rest.." ) )
        .should().callMethod( com.wikantik.work.WorkClaimsService.class, "sweepExpiredClaims" )
        .orShould().callMethod( com.wikantik.work.WorkClaimsService.class, "sweepStanding" )
        .because( "the claim sweeps (expiry, and sponsors who lost standing) are run by the scheduler, never on a "
            + "caller's request" );

    @ArchTest
    static final ArchRule only_the_work_packages_touch_the_store = noClasses()
        .that( not( resideInAPackage( "com.wikantik.work" ) ) )
        .and( not( equivalentTo( com.wikantik.work.runtime.WorkWiring.class ) ) )
        .should().dependOnClassesThat().haveFullyQualifiedName( "com.wikantik.work.WorkStore" )
        .orShould().dependOnClassesThat().haveFullyQualifiedName( "com.wikantik.work.JdbcWorkStore" )
        .orShould().dependOnClassesThat().haveFullyQualifiedName( "com.wikantik.work.WorkCatalogStore" )
        .orShould().dependOnClassesThat().haveFullyQualifiedName( "com.wikantik.work.WorkRegistryStore" )
        .orShould().dependOnClassesThat().haveFullyQualifiedName( "com.wikantik.work.WorkClaimStore" )
        .orShould().dependOnClassesThat().haveFullyQualifiedName( "com.wikantik.work.WorkCredentialStore" )
        .orShould().dependOnClassesThat().haveFullyQualifiedName( "com.wikantik.work.WorkFindStore" )
        .orShould().dependOnClassesThat().haveFullyQualifiedName( "com.wikantik.work.WorkFilterStore" )
        .orShould().dependOnClassesThat().haveFullyQualifiedName( "com.wikantik.work.WorkAttachmentStore" )
        .orShould().dependOnClassesThat().haveFullyQualifiedName( "com.wikantik.work.WorkCodeHostStore" )
        .because( "WorkService is the only door to work data; the store and its sub-stores have no visibility check" );

    /**
     * The flake's cause: importing the {@code target/test-classes} root walked into a {@code TestEngine} page repository
     * that another fork deleted mid-scan. The rules above import only {@link com.wikantik.architecture.ProductionPackageLocations},
     * so none of those locations may be, or lie under, the test-classes root; and every class the rules are about must
     * be served from one of them. Checked on the locations themselves, so no second classpath import is paid for here.
     */
    @org.junit.jupiter.api.Test
    void importingNeverWalksTheTestClassesRoot() throws Exception {
        final String root = WorkAccessArchTest.class.getProtectionDomain().getCodeSource().getLocation().toURI().toString();
        final java.util.Set< com.tngtech.archunit.core.importer.Location > locations =
            new com.wikantik.architecture.ProductionPackageLocations().get( getClass() );
        org.junit.jupiter.api.Assertions.assertFalse( locations.isEmpty(), "production locations were found" );
        final java.util.List< String > uris = new java.util.ArrayList<>();
        for ( final com.tngtech.archunit.core.importer.Location location : locations ) {
            final String uri = location.asURI().toString();
            org.junit.jupiter.api.Assertions.assertFalse( uri.contains( "/test-classes/" ) || uri.startsWith( root ),
                "the import must not walk test-classes: " + uri );
            uris.add( uri );
        }
        for ( final Class< ? > c : java.util.List.of( WorkResourceBase.class,
                com.wikantik.work.runtime.WorkWiring.class, com.wikantik.work.WorkStore.class,
                com.wikantik.work.WorkClaimsService.class ) ) {
            final String resource = c.getResource( c.getSimpleName() + ".class" ).toString();
            org.junit.jupiter.api.Assertions.assertTrue( uris.stream().anyMatch( resource::startsWith ),
                "the rules above see " + c.getName() );
        }
    }
}
