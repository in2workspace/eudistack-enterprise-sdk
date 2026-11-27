plugins {
    id("eudistack.java-library")
}

description = "EUDIStack tenancy starter for WebFlux/R2DBC: Reactor context, tenant web filter and ConnectionFactory."
version = rootProject.version

dependencies {
    api(project(":eudistack-tenancy-core"))
}
