plugins {
    id("eudistack.java-library")
}

description = "EUDIStack tenancy starter for Servlet/JDBC: ScopedValue context, tenant filter and DataSource."
version = rootProject.version

dependencies {
    api(project(":eudistack-tenancy-core"))
    // Design AD-1: the tenancy starter brings the observability of the platform, and the JDBC proxy of its stack.
    api(project(":eudistack-observability-starter"))
    implementation(libs.datasource.micrometer.spring.boot)
    implementation(libs.datasource.micrometer.opentelemetry)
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
    testImplementation("io.opentelemetry:opentelemetry-sdk-testing")
    testRuntimeOnly("org.postgresql:postgresql")
}

// SDK-02, AC-16: the Servlet starter brings neither WebFlux nor R2DBC nor r2dbc-proxy to the service, and it brings
// the observability starter.
val forbiddenOnRuntimeClasspath = listOf(
    "org.springframework:spring-webflux",
    "io.projectreactor.netty:",
    "io.r2dbc:",
    "org.springframework:spring-r2dbc",
)
val requiredOnRuntimeClasspath = "com.eudistack:eudistack-observability-starter:"

val verifyStackIsolation = tasks.register("verifyStackIsolation") {
    description = "Fails if the runtime classpath of the Servlet starter brings the reactive stack."
    group = "verification"
    val runtime = configurations.runtimeClasspath
    inputs.files(runtime)
    doLast {
        val modules = runtime.get().incoming.resolutionResult.allComponents.map { it.moduleVersion.toString() }
        val offending = modules.filter { module -> forbiddenOnRuntimeClasspath.any { module.startsWith(it) } }
        check(offending.isEmpty()) { "The Servlet starter must not bring the reactive stack: $offending" }
        check(modules.any { it.startsWith(requiredOnRuntimeClasspath) }) {
            "The Servlet starter must bring eudistack-observability-starter"
        }
    }
}

tasks.named("check") {
    dependsOn(verifyStackIsolation)
}
