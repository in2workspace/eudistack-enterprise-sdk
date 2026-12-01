plugins {
    id("eudistack.java-library")
}

description = "EUDIStack tenancy starter for Servlet/JDBC: ScopedValue context, tenant filter and DataSource."
version = rootProject.version

dependencies {
    api(project(":eudistack-tenancy-core"))
    api("org.springframework:spring-web")
    implementation("org.slf4j:slf4j-api")
    // The Micrometer snapshot that the executor wrapper carries to the worker thread (design AD-6).
    implementation("io.micrometer:context-propagation")
    // The servlet container is the service's: compiled against, never brought.
    compileOnly("jakarta.servlet:jakarta.servlet-api")
    annotationProcessor("org.springframework.boot:spring-boot-autoconfigure-processor")

    testImplementation(testFixtures(project(":eudistack-tenancy-core")))
    testImplementation("jakarta.servlet:jakarta.servlet-api")
    testImplementation("org.springframework:spring-jdbc")
    testImplementation("com.zaxxer:HikariCP")
    testRuntimeOnly("org.postgresql:postgresql")
}

// SDK-02: the Servlet starter brings neither WebFlux nor R2DBC to the service.
val forbiddenOnRuntimeClasspath = listOf(
    "org.springframework:spring-webflux",
    "io.projectreactor.netty:",
    "io.r2dbc:",
    "org.springframework:spring-r2dbc",
)

val verifyStackIsolation = tasks.register("verifyStackIsolation") {
    description = "Fails if the runtime classpath of the Servlet starter brings the reactive stack."
    group = "verification"
    val runtime = configurations.runtimeClasspath
    inputs.files(runtime)
    doLast {
        val modules = runtime.get().incoming.resolutionResult.allComponents.map { it.moduleVersion.toString() }
        val offending = modules.filter { module -> forbiddenOnRuntimeClasspath.any { module.startsWith(it) } }
        check(offending.isEmpty()) { "The Servlet starter must not bring the reactive stack: $offending" }
    }
}

tasks.named("check") {
    dependsOn(verifyStackIsolation)
}
