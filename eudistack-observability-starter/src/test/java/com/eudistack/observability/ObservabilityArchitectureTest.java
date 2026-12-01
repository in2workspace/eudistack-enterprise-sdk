package com.eudistack.observability;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;

import org.junit.jupiter.api.Test;

/** AC-16, AD-1: the observability module depends on no web stack, no database proxy and no tenancy starter. */
class ObservabilityArchitectureTest {

    private static final JavaClasses OBSERVABILITY = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.eudistack.observability");

    @Test
    void observabilityClasses_any_doNotDependOnWebFluxSpringMvcOrServlet() {
        // Act & Assert
        noClasses().should().dependOnClassesThat()
                .resideInAnyPackage("org.springframework.web.reactive..", "org.springframework.web.servlet..",
                        "jakarta.servlet..", "reactor.netty..")
                .check(OBSERVABILITY);
    }

    @Test
    void observabilityClasses_any_doNotDependOnTheDatabaseProxies() {
        // Act & Assert
        noClasses().should().dependOnClassesThat()
                .resideInAnyPackage("io.r2dbc..", "net.ttddyy..")
                .check(OBSERVABILITY);
    }

    @Test
    void observabilityClasses_any_doNotDependOnTheTenancyStarters() {
        // Act & Assert
        noClasses().should().dependOnClassesThat()
                .resideInAnyPackage("com.eudistack.tenancy.web..", "com.eudistack.tenancy.webflux..")
                .check(OBSERVABILITY);
    }
}
