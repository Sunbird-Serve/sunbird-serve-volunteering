package org.sunbird.serve.identity;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * Keeps the Identity module reusable. Gradle already gives it no dependency on the Volunteering project;
 * these rules also catch a copied class or a reflective shortcut.
 */
@AnalyzeClasses(packages = "org.sunbird.serve.identity", importOptions = ImportOption.DoNotIncludeTests.class)
class IdentityArchitectureTest {

    @ArchTest
    static final ArchRule identity_does_not_depend_on_volunteering = noClasses()
            .that().resideInAnyPackage("org.sunbird.serve.identity..")
            .should().dependOnClassesThat().resideInAnyPackage("com.sunbird.serve.volunteering..");

    @ArchTest
    static final ArchRule identity_is_role_agnostic = noClasses()
            .that().resideInAnyPackage("org.sunbird.serve.identity..")
            .should().dependOnClassesThat().haveSimpleNameContaining("Agency")
            .orShould().dependOnClassesThat().haveSimpleNameContaining("Volunteer");

    @ArchTest
    static final ArchRule public_api_does_not_use_internals = noClasses()
            .that().resideInAPackage("org.sunbird.serve.identity.api..")
            .should().dependOnClassesThat().resideInAnyPackage("org.sunbird.serve.identity.internal..", "org.sunbird.serve.identity.config..");

    @ArchTest
    static final ArchRule public_api_exposes_no_registry_or_provider_types = noClasses()
            .that().resideInAPackage("org.sunbird.serve.identity.api..")
            .should().dependOnClassesThat().resideInAnyPackage(
                    "org.springframework..", "com.fasterxml..", "org.flywaydb..", "reactor..", "jakarta.persistence..", "org.hibernate..");

    /** The migration reads Keycloak and the registry only. It has no way to write to either. */
    @ArchTest
    static final ArchRule migration_cannot_write_to_the_registry_or_keycloak = noClasses()
            .that().haveSimpleNameStartingWith("Migration").or().haveSimpleName("MappingMigration")
            .or().haveSimpleName("RcRegistryUsers").or().haveSimpleName("KeycloakAccountReader")
            .should().callMethod(org.sunbird.serve.identity.internal.RcUserClient.class, "create", com.fasterxml.jackson.databind.node.ObjectNode.class)
            .orShould().callMethod(org.sunbird.serve.identity.internal.RcUserClient.class, "update", String.class, com.fasterxml.jackson.databind.node.ObjectNode.class)
            .orShould().callMethod(org.sunbird.serve.identity.internal.RcUserClient.class, "delete", String.class)
            .orShould().dependOnClassesThat().haveFullyQualifiedName("org.sunbird.serve.identity.api.AccountProvisioner");

    @ArchTest
    static final ArchRule nothing_in_the_module_exposes_an_http_endpoint = noClasses()
            .that().resideInAnyPackage("org.sunbird.serve.identity..")
            .should().beAnnotatedWith("org.springframework.web.bind.annotation.RestController")
            .orShould().beAnnotatedWith("org.springframework.stereotype.Controller");

    @ArchTest
    static final ArchRule mapping_types_carry_no_registry_or_volunteer_data = noClasses()
            .that().haveSimpleNameStartingWith("IdentityMapping").or().haveSimpleName("ExternalIdentity")
            .or().haveSimpleName("MappingEvent").or().haveSimpleName("Resolution")
            .should().dependOnClassesThat().haveSimpleName("IdentityUser");}
