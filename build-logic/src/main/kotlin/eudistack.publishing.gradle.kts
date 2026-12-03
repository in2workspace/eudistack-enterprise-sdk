// Publication shared by every module, the BOM included. `publishToMavenLocal` leaves the artifacts on this
// machine; `publish` uploads them to GitHub Packages, which only the Publish workflow does, on a release tag.
plugins {
    `maven-publish`
}

group = rootProject.group
version = rootProject.version

publishing {
    repositories {
        maven {
            name = "GitHubPackages"
            url = uri("https://maven.pkg.github.com/in2workspace/eudistack-enterprise-sdk")
            credentials {
                username = System.getenv("GITHUB_ACTOR")
                password = System.getenv("GITHUB_TOKEN")
            }
        }
    }
    publications.withType<MavenPublication>().configureEach {
        pom {
            name = project.name
            description = provider { project.description }
            url = "https://github.com/in2workspace/eudistack-enterprise-sdk"
            licenses {
                license {
                    name = "Apache-2.0"
                    url = "https://www.apache.org/licenses/LICENSE-2.0"
                }
            }
            scm {
                url = "https://github.com/in2workspace/eudistack-enterprise-sdk"
                connection = "scm:git:https://github.com/in2workspace/eudistack-enterprise-sdk.git"
            }
        }
    }
}
