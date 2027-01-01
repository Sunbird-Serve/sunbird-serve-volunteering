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

    /** Mapping writes are for trusted internal workflows and the migration tool. No controller may reach them. */
    @ArchTest
    static final ArchRule controllers_cannot_write_identity_mappings = noClasses()
            .that().resideInAPackage("..controllers..")
            .should().dependOnClassesThat().haveFullyQualifiedName("org.sunbird.serve.identity.api.IdentityMappingAdmin");

    @ArchTest
    static final ArchRule only_the_identity_compat_package_uses_the_resolver = noClasses()
            .that().resideInAnyPackage("com.sunbird.serve.volunteering..controllers..", "com.sunbird.serve.volunteering.config..")
            .should().dependOnClassesThat().haveFullyQualifiedName("org.sunbird.serve.identity.api.IdentityResolver");
}
