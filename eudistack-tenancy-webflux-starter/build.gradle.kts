plugins {
    id("eudistack.java-library")
}

description = "EUDIStack tenancy starter for WebFlux/R2DBC: Reactor context, tenant web filter and ConnectionFactory."
version = rootProject.version

dependencies {
    api(project(":eudistack-tenancy-core"))
    api("org.springframework:spring-webflux")
    api("io.r2dbc:r2dbc-spi")
    // Propagates the tenant of the Reactor Context to the MDC (ThreadLocalAccessor).
    implementation("io.micrometer:context-propagation")
    implementation("org.slf4j:slf4j-api")
    annotationProcessor("org.springframework.boot:spring-boot-autoconfigure-processor")

    testImplementation(testFixtures(project(":eudistack-tenancy-core")))
    testImplementation("org.springframework:spring-r2dbc")
    testImplementation("io.r2dbc:r2dbc-pool")
    testImplementation("io.projectreactor:reactor-test")
    testRuntimeOnly("org.postgresql:r2dbc-postgresql")
}

// SDK-02: the WebFlux starter brings neither the Servlet API nor a Servlet stack to the service.
val forbiddenOnRuntimeClasspath = listOf(
    "jakarta.servlet:",
    "org.springframework:spring-webmvc",
    "org.apache.tomcat",
    "org.eclipse.jetty",
    "io.undertow:",
)

val verifyStackIsolation = tasks.register("verifyStackIsolation") {
    description = "Fails if the runtime classpath of the WebFlux starter brings the Servlet stack."
    group = "verification"
    val runtime = configurations.runtimeClasspath
    inputs.files(runtime)
    doLast {
        val modules = runtime.get().incoming.resolutionResult.allComponents.map { it.moduleVersion.toString() }
        val offending = modules.filter { module -> forbiddenOnRuntimeClasspath.any { module.startsWith(it) } }
        check(offending.isEmpty()) { "The WebFlux starter must not bring the Servlet stack: $offending" }
    }
}

tasks.named("check") {
    dependsOn(verifyStackIsolation)
}
