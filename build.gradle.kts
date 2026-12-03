// The single version of the public modules. The Publish workflow checks that the release tag matches this line.
version = "0.3.0"
group = "com.eudistack"

plugins {
    // CycloneDX SBOM of every module, for the release and for the license gate (conv-seguridad.md, SEC-29).
    id("org.cyclonedx.bom") version "2.2.0"
}

// Versions fixed with a lock file per module (SEC-29). After changing a dependency:
// ./gradlew resolveAndLockAll --write-locks
allprojects {
    dependencyLocking {
        lockAllConfigurations()
    }
}

tasks.register("resolveAndLockAll") {
    description = "Resolves every resolvable configuration of every module, to write the lock files."
    notCompatibleWithConfigurationCache("Resolves configurations of all projects at execution time")
    doFirst {
        require(gradle.startParameter.isWriteDependencyLocks) { "Run it with --write-locks" }
    }
    doLast {
        allprojects.forEach { project ->
            project.configurations.filter { it.isCanBeResolved }.forEach { it.resolve() }
        }
    }
}

tasks.named<org.cyclonedx.gradle.CycloneDxTask>("cyclonedxBom") {
    includeConfigs.set(listOf("runtimeClasspath"))
    schemaVersion.set("1.6")
    destination.set(layout.buildDirectory.dir("reports/sbom").get().asFile)
    outputName.set("sbom")
    outputFormat.set("json")
    includeBomSerialNumber.set(false)
    includeLicenseText.set(false)
}
