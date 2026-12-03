package com.eudistack.tenancy.webflux;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;

import org.junit.jupiter.api.Test;

/** AC-02, SDK-02: the WebFlux starter, and the core it brings, never reach the Servlet stack. */
class WebFluxStarterArchitectureTest {

    private static final JavaClasses SDK = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .withImportOption(location -> !location.contains("/testFixtures/") && !location.contains("test-fixtures"))
            .importPackages("com.eudistack.tenancy");

    @Test
    void sdkClasses_webfluxStarter_doNotDependOnJakartaServlet() {
        // Act & Assert
        noClasses().should().dependOnClassesThat().resideInAPackage("jakarta.servlet..").check(SDK);
    }

    @Test
    void sdkClasses_webfluxStarter_doNotDependOnSpringWebMvcNorServletSupport() {
        // Act & Assert
        noClasses().should().dependOnClassesThat()
                .resideInAnyPackage("org.springframework.web.servlet..", "org.springframework.web.filter..",
                        "org.springframework.boot.web.servlet..")
                .check(SDK);
    }

    @Test
    void sdkClasses_webfluxStarter_doNotDependOnTheServletStarter() {
        // Act & Assert
        noClasses().should().dependOnClassesThat().resideInAPackage("com.eudistack.tenancy.web")
                .orShould().dependOnClassesThat().resideInAPackage("com.eudistack.tenancy.web.autoconfigure")
                .allowEmptyShould(true)
                .check(SDK);
    }

    // AC-16
    @Test
    void sdkClasses_webFluxStarter_doNotDependOnTheJdbcProxy() {
        // Act & Assert
        noClasses().should().dependOnClassesThat().resideInAnyPackage("net.ttddyy..")
                .check(SDK);
    }
}
