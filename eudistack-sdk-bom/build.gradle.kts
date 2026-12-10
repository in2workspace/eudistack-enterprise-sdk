// com.eudistack:eudistack-sdk-bom — constrains the public modules to the version of this repository, and the
// observability libraries Spring Boot 3.5.x does not manage (design-sdk-observabilidad.md §5.1). It does not
// constrain com.eudistack:auditoria-spring-boot-starter, which keeps the version of its private repository, and it
// does not import the OpenTelemetry instrumentation BOM: opentelemetry-api stays on the version Boot governs. It
// imports the gRPC BOM, so every io.grpc artifact a service gets resolves to one version, and the Jackson 3 BOM, so
// the tools.jackson of logstash-logback-encoder resolves to the patched line the SDK is tested with. Boot 3.5
// manages neither, so neither imposes a Boot line.
plugins {
    `java-platform`
    id("eudistack.publishing")
}

description = "EUDIStack platform SDK BOM: one version for the public modules."
version = rootProject.version

javaPlatform {
    allowDependencies()
}

dependencies {
    api(platform(libs.grpc.bom))
    api(platform(libs.jackson3.bom))
    constraints {
        api(project(":eudistack-tenancy-core"))
        api(project(":eudistack-observability-starter"))
        api(project(":eudistack-tenancy-web-starter"))
        api(project(":eudistack-tenancy-webflux-starter"))
        api(libs.logstash.logback.encoder)
        api(libs.opentelemetry.logback.appender)
        api(libs.opentelemetry.proto)
        api(libs.datasource.micrometer.spring.boot)
        api(libs.datasource.micrometer.opentelemetry)
        api(libs.r2dbc.proxy)
    }
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["javaPlatform"])
        }
    }
}
