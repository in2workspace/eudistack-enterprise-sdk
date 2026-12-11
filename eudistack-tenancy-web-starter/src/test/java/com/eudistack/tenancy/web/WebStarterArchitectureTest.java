package com.eudistack.tenancy.web;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;

import org.junit.jupiter.api.Test;

/** AC-02, SDK-02: the Servlet starter, and the core it brings, never reach the reactive stack. */
class WebStarterArchitectureTest {

    private static final JavaClasses SDK = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .withImportOption(location -> !location.contains("/testFixtures/") && !location.contains("test-fixtures"))
            .importPackages("com.eudistack.tenancy");

    @Test
    void sdkClasses_servletStarter_doNotDependOnSpringWebReactive() {
        // Act & Assert
        noClasses().should().dependOnClassesThat().resideInAPackage("org.springframework.web.reactive..")
                .check(SDK);
    }

    @Test
    void sdkClasses_servletStarter_doNotDependOnReactorNorR2dbc() {
        // Act & Assert
        noClasses().should().dependOnClassesThat()
                .resideInAnyPackage("reactor..", "io.r2dbc..", "org.springframework.r2dbc..")
                .because("AC-16: the Servlet starter brings neither R2DBC nor r2dbc-proxy")
                .check(SDK);
    }

    // EC-07
    @Test
    void sdkClasses_servletStarter_doNotCallTheReactorContextPropagationHook() {
        // Act & Assert
        noClasses().should().dependOnClassesThat().haveFullyQualifiedName("reactor.core.publisher.Hooks")
                .because("EC-07: only the WebFlux starter turns on Reactor's automatic context propagation")
                .check(SDK);
    }

    @Test
    void sdkClasses_servletStarter_doNotDependOnTheWebFluxStarter() {
        // Act & Assert
        noClasses().should().dependOnClassesThat().resideInAPackage("com.eudistack.tenancy.webflux..")
                .allowEmptyShould(true)
                .check(SDK);
    }

    @Test
    void coreClasses_any_doNotDependOnAnyWebStack() {
        // Act & Assert
        noClasses().that().resideInAPackage("com.eudistack.tenancy")
                .should().dependOnClassesThat()
                .resideInAnyPackage("jakarta.servlet..", "org.springframework.web..", "reactor..", "io.r2dbc..")
                .check(SDK);
    }
}
