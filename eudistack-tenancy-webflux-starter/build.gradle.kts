plugins {
    id("eudistack.java-library")
}

description = "EUDIStack tenancy starter for WebFlux/R2DBC: Reactor context, tenant web filter and ConnectionFactory."
version = rootProject.version

dependencies {
    api(project(":eudistack-tenancy-core"))
    // Design AD-1: the tenancy starter brings the observability of the platform, and the R2DBC proxy of its stack.
    api(project(":eudistack-observability-starter"))
    implementation("io.r2dbc:r2dbc-proxy")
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
    testImplementation("io.opentelemetry:opentelemetry-sdk-testing")
    testRuntimeOnly("org.postgresql:r2dbc-postgresql")
    // AC-05: Flyway migrates over JDBC next to the R2DBC business pool.
    testRuntimeOnly("org.postgresql:postgresql")
}

// SDK-02: the WebFlux starter brings neither the Servlet API nor a Servlet stack to the service.
val forbiddenOnRuntimeClasspath = listOf(
    "jakarta.servlet:",
    "org.springframework:spring-webmvc",
    "org.apache.tomcat",
    "org.eclipse.jetty",
    "io.undertow:",
    // AC-16: the JDBC proxy is the Servlet starter's; a reactive service with Flyway JDBC must not get it.
    "net.ttddyy",
)
val requiredOnRuntimeClasspath = "com.eudistack:eudistack-observability-starter:"

val verifyStackIsolation = tasks.register("verifyStackIsolation") {
    description = "Fails if the runtime classpath of the WebFlux starter brings the Servlet stack or the JDBC proxy."
    group = "verification"
    val runtime = configurations.runtimeClasspath
    inputs.files(runtime)
    doLast {
        val modules = runtime.get().incoming.resolutionResult.allComponents.map { it.moduleVersion.toString() }
        val offending = modules.filter { module -> forbiddenOnRuntimeClasspath.any { module.startsWith(it) } }
        check(offending.isEmpty()) { "The WebFlux starter must not bring the Servlet stack: $offending" }
        check(modules.any { it.startsWith(requiredOnRuntimeClasspath) }) {
            "The WebFlux starter must bring eudistack-observability-starter"
        }
    }
}

tasks.named("check") {
    dependsOn(verifyStackIsolation)
}
