plugins {
    id("eudistack.java-library")
}

description = "EUDIStack tenancy starter for Servlet/JDBC: ScopedValue context, tenant filter and DataSource."
version = rootProject.version

dependencies {
    api(project(":eudistack-tenancy-core"))
}
