// A library, not an application: no Spring Boot plugin, only its BOM, on the Boot line of the services.
plugins {
    `java-library`
    jacoco
    checkstyle
    id("io.spring.dependency-management")
    id("eudistack.publishing")
}

val libs = the<VersionCatalogsExtension>().named("libs")
fun version(alias: String): String = libs.findVersion(alias).get().requiredVersion

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
    withSourcesJar()
}

dependencyManagement {
    imports {
        mavenBom("org.springframework.boot:spring-boot-dependencies:${version("spring-boot")}")
        // Imported after Boot, so it wins in the build and tests of the SDK: Jackson 2 with the fix of
        // CVE-2026-89407. The published POMs do not carry it: the service keeps the Jackson 2 of its Boot.
        mavenBom("com.fasterxml.jackson:jackson-bom:${version("jackson2")}")
        // Jackson 3, which logstash-logback-encoder brings, with the fix of CVE-2026-29062. The service gets the
        // same line through eudistack-sdk-bom.
        mavenBom("tools.jackson:jackson-bom:${version("jackson3")}")
    }
    // The published POM carries the resolved versions (versionMapping), not an import of the Boot BOM: the
    // modules do not impose a Boot line on the consuming service.
    generatedPomCustomization {
        enabled(false)
    }
}

dependencies {
    "testImplementation"("org.springframework.boot:spring-boot-starter-test")
    "testImplementation"(libs.findLibrary("archunit-junit5").get())
    "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
    // Only for the Checkstyle tool, which is not published: the patched versions of what it brings, which the
    // vulnerability scan of the lock files would otherwise report (SEC-29).
    constraints {
        "checkstyle"("com.google.guava:guava:33.8.0-jre") { because("CVE-2026-102554") }
        "checkstyle"("org.codehaus.plexus:plexus-utils:3.6.4") { because("CVE-2025-67030") }
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.add("-parameters")
}

// httpcore5 is managed by Boot, whose version (5.3.6) the dependency management plugin also applies to the
// Checkstyle tool: raised only there (SEC-29), as CVE-2026-54399 and CVE-2026-54428 are fixed in 5.4.3. The modules
// keep the version of Boot.
configurations.named("checkstyle") {
    resolutionStrategy.eachDependency {
        if (requested.group == "org.apache.httpcomponents.core5") {
            useVersion("5.4.4")
            because("CVE-2026-54399, CVE-2026-54428")
        }
    }
}

checkstyle {
    toolVersion = version("checkstyle")
    configFile = rootProject.file("config/checkstyle/checkstyle.xml")
    configProperties = mapOf(
        "org.checkstyle.google.suppressionfilter.config" to rootProject.file("config/checkstyle/suppressions.xml").path,
    )
    maxWarnings = 0
}

jacoco {
    toolVersion = version("jacoco")
}

// Unit tests (*Test) run without Docker. Integration tests (*IT) need Testcontainers (PostgreSQL) and run in
// their own task, which `check` also runs.
tasks.named<Test>("test") {
    useJUnitPlatform()
    exclude("**/*IT.class")
}

val integrationTest = tasks.register<Test>("integrationTest") {
    description = "Runs the Testcontainers integration tests (*IT)."
    group = "verification"
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform()
    include("**/*IT.class")
    shouldRunAfter(tasks.named("test"))
}

// Coverage counts both suites: the database adapters are only exercised by the integration tests.
val coverageData = fileTree(layout.buildDirectory) {
    include("jacoco/test.exec", "jacoco/integrationTest.exec")
}

tasks.named<JacocoReport>("jacocoTestReport") {
    dependsOn(tasks.named("test"), integrationTest)
    executionData.setFrom(coverageData)
    reports {
        xml.required = true
        html.required = true
    }
}

tasks.named<JacocoCoverageVerification>("jacocoTestCoverageVerification") {
    dependsOn(tasks.named("jacocoTestReport"))
    executionData.setFrom(coverageData)
    violationRules {
        rule {
            limit {
                minimum = "0.80".toBigDecimal()
            }
        }
    }
}

tasks.named("check") {
    dependsOn(integrationTest, tasks.named("jacocoTestCoverageVerification"))
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
            // Dependencies are declared without versions (Boot BOM): publish the resolved ones.
            versionMapping {
                usage("java-api") {
                    fromResolutionOf("runtimeClasspath")
                }
                usage("java-runtime") {
                    fromResolutionResult()
                }
            }
        }
    }
}
