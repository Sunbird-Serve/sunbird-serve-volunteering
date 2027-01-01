package com.sunbird.serve.volunteering;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/** Volunteering may use the Identity module's public API only. The dependency never runs the other way. */
@AnalyzeClasses(packages = {"com.sunbird.serve.volunteering", "org.sunbird.serve.identity"}, importOptions = ImportOption.DoNotIncludeTests.class)
class IdentityBoundaryArchitectureTest {

    @ArchTest
    static final ArchRule volunteering_uses_only_identity_api = noClasses()
            .that().resideInAPackage("com.sunbird.serve.volunteering..")
            .should().dependOnClassesThat().resideInAnyPackage("org.sunbird.serve.identity.internal..", "org.sunbird.serve.identity.config..");

    @ArchTest
    static final ArchRule identity_does_not_depend_on_volunteering = noClasses()
            .that().resideInAPackage("org.sunbird.serve.identity..")
            .should().dependOnClassesThat().resideInAPackage("com.sunbird.serve.volunteering..");
}
