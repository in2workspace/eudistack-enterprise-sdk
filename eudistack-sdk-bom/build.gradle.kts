// com.eudistack:eudistack-sdk-bom — constrains the public modules to the version of this repository. It does not
// constrain com.eudistack:auditoria-spring-boot-starter, which keeps the version of its private repository.
plugins {
    `java-platform`
    id("eudistack.publishing")
}

description = "EUDIStack platform SDK BOM: one version for the public modules."
version = rootProject.version

dependencies {
    constraints {
        api(project(":eudistack-tenancy-core"))
        api(project(":eudistack-tenancy-web-starter"))
        api(project(":eudistack-tenancy-webflux-starter"))
    }
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["javaPlatform"])
        }
    }
}
