// The single version of the public modules. The Publish workflow checks that the release tag matches this line.
version = "0.3.0"
group = "com.eudistack"

plugins {
    // CycloneDX SBOM of every module, for the release and for the license gate (conv-seguridad.md, SEC-29).
    id("org.cyclonedx.bom") version "2.2.0"
    // SonarCloud analysis from the CI, with the coverage of every module (same version as the issuer).
    id("org.sonarqube") version "7.2.2.6593"
}

sonar {
    properties {
        property("sonar.projectKey", "in2workspace_eudistack-enterprise-sdk")
        property("sonar.organization", "in2workspace")
        property("sonar.host.url", "https://sonarcloud.io")
    }
}

// Each module reports its own coverage: unit and integration tests together (jacocoTestReport, build-logic).
subprojects {
    plugins.withId("jacoco") {
        sonar {
            properties {
                property(
                    "sonar.coverage.jacoco.xmlReportPaths",
                    layout.buildDirectory.file("reports/jacoco/test/jacocoTestReport.xml").get().asFile.path,
                )
            }
        }
    }
}

// Versions fixed with a lock file per module, and an empty one for the root, which has no configurations (SEC-29).
// Strict: a configuration without lock state fails the build, so a new module without its gradle.lockfile cannot
// pass the CI unseen by Trivy, which reads the lock files.
// After changing a dependency:
// ./gradlew resolveAndLockAll --write-locks
allprojects {
    dependencyLocking {
        lockAllConfigurations()
        lockMode.set(LockMode.STRICT)
    }
}

tasks.register("resolveAndLockAll") {
    group = "dependencies"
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
    // The modules of this repository appear as components of the aggregated SBOM without the licence of their
    // POM: they are Apache-2.0 (LICENSE), and the license gate needs it declared.
    doLast {
        val sbom = layout.buildDirectory.file("reports/sbom/sbom.json").get().asFile
        @Suppress("UNCHECKED_CAST")
        val json = groovy.json.JsonSlurper().parse(sbom) as MutableMap<String, Any?>
        @Suppress("UNCHECKED_CAST")
        (json["components"] as? List<MutableMap<String, Any?>>).orEmpty()
            .filter { it["group"] == project.group.toString() }
            .forEach { it["licenses"] = listOf(mapOf("license" to mapOf("id" to "Apache-2.0"))) }
        sbom.writeText(groovy.json.JsonOutput.prettyPrint(groovy.json.JsonOutput.toJson(json)))
    }
}
