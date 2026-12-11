// Public platform SDK of EUDIStack: one version for every public module (design-sdk-multimodulo.md, AD-1).
// The audit starter is not here: it stays in the private repository eudistack-platform-audit-starter (AD-2).
pluginManagement {
    includeBuild("build-logic")
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        mavenCentral()
    }
}

rootProject.name = "eudistack-enterprise-sdk"

include(
    "eudistack-sdk-bom",
    "eudistack-tenancy-core",
    "eudistack-observability-starter",
    "eudistack-tenancy-web-starter",
    "eudistack-tenancy-webflux-starter",
)
