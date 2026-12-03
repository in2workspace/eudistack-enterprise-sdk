plugins {
    id("eudistack.java-library")
}

description = "EUDIStack observability starter: OTLP gRPC export, Actuator defaults, Logback base and personal data mask."
version = rootProject.version

dependencies {
    api(project(":eudistack-tenancy-core"))
    // Actuator, Micrometer Tracing over OpenTelemetry and the two meter registries (design §5.1). No web stack.
    api("org.springframework.boot:spring-boot-starter-actuator")
    api("io.micrometer:micrometer-tracing-bridge-otel")
    api("io.micrometer:micrometer-registry-otlp")
    implementation("io.micrometer:micrometer-registry-prometheus")
    // Traces and logs leave through the gRPC channel of this module (AD-3): the OTLP exporters use the grpc-java
    // sender on that channel, not the OkHttp one.
    implementation("io.opentelemetry:opentelemetry-exporter-otlp") {
        exclude(group = "io.opentelemetry", module = "opentelemetry-exporter-sender-okhttp")
    }
    implementation("io.opentelemetry:opentelemetry-exporter-sender-grpc-managed-channel")
    implementation(platform(libs.grpc.bom))
    implementation("io.grpc:grpc-netty-shaded")
    implementation("io.grpc:grpc-stub")
    implementation("io.grpc:grpc-protobuf")
    implementation(libs.opentelemetry.proto)
    implementation("org.slf4j:slf4j-api")
    // Logback base (design AD-5): JSON outside the local profile, and the OTLP appender of the logs.
    api(libs.logstash.logback.encoder)
    api(libs.opentelemetry.logback.appender)
    annotationProcessor("org.springframework.boot:spring-boot-autoconfigure-processor")
    annotationProcessor("org.springframework.boot:spring-boot-configuration-processor")

    testImplementation("io.opentelemetry:opentelemetry-sdk-testing")
}

// AD-1, FR-10: the observability module brings no web stack and no database proxy to the service.
val forbiddenOnRuntimeClasspath = listOf(
    "org.springframework:spring-webflux",
    "org.springframework:spring-webmvc",
    "jakarta.servlet:",
    "io.projectreactor.netty:",
    "io.r2dbc:",
    "net.ttddyy.observation:",
)

val verifyStackIsolation = tasks.register("verifyStackIsolation") {
    description = "Fails if the runtime classpath of the observability starter brings a web stack or a database proxy."
    group = "verification"
    val runtime = configurations.runtimeClasspath
    inputs.files(runtime)
    doLast {
        val modules = runtime.get().incoming.resolutionResult.allComponents.map { it.moduleVersion.toString() }
        val offending = modules.filter { module -> forbiddenOnRuntimeClasspath.any { module.startsWith(it) } }
        check(offending.isEmpty()) { "The observability starter must not bring a web stack or a database proxy: $offending" }
    }
}

tasks.named("check") {
    dependsOn(verifyStackIsolation)
}
