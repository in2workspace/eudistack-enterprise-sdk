plugins {
    id("eudistack.java-library")
    `java-test-fixtures`
}

description = "EUDIStack tenancy core: tenant slug, SET LOCAL SQL, properties and the Flyway tenant migrator."
version = rootProject.version

dependencies {
    // FlywayProperties and the auto-configuration support live in spring-boot-autoconfigure.
    api("org.springframework.boot:spring-boot-autoconfigure")
    api("org.flywaydb:flyway-core")
    implementation("org.flywaydb:flyway-database-postgresql")
    implementation("org.slf4j:slf4j-api")
    annotationProcessor("org.springframework.boot:spring-boot-autoconfigure-processor")
    annotationProcessor("org.springframework.boot:spring-boot-configuration-processor")

    // PostgreSQL 17 with the platform roles, shared by the integration tests of the three modules.
    testFixturesApi("org.testcontainers:postgresql")
    testFixturesApi("org.testcontainers:junit-jupiter")
    testFixturesImplementation("org.postgresql:postgresql")

    testRuntimeOnly("org.postgresql:postgresql")
}

// The test fixtures are for this repository's tests only: they are not part of the published module.
val javaComponent = components["java"] as AdhocComponentWithVariants
javaComponent.withVariantsFromConfiguration(configurations["testFixturesApiElements"]) { skip() }
javaComponent.withVariantsFromConfiguration(configurations["testFixturesRuntimeElements"]) { skip() }
