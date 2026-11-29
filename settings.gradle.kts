import io.github.siloverse.build.SiloverseBuild

pluginManagement {
    repositories {
        maven {
            url = uri("https://maven.pkg.github.com/siloverse/siloverse-build")
            credentials {
                username = providers.gradleProperty("gpr.user").orElse(System.getenv("GITHUB_ACTOR")).orNull
                password = providers.gradleProperty("gpr.key").orElse(System.getenv("GITHUB_TOKEN")).orNull
            }
        }
        gradlePluginPortal()
        mavenCentral()
        mavenLocal()
    }
}

plugins {
    id("io.github.siloverse.parent") version "1.11.2" apply false
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositories {
        maven {
            url = uri("https://maven.pkg.github.com/siloverse/siloverse-build")
            credentials {
                username = providers.gradleProperty("gpr.user").orElse(System.getenv("GITHUB_ACTOR")).orNull
                password = providers.gradleProperty("gpr.key").orElse(System.getenv("GITHUB_TOKEN")).orNull
            }
        }
        mavenCentral()
    }
    versionCatalogs {
        create("libs") {
            from("io.github.siloverse.gradle:version-catalog:${SiloverseBuild.version}")
        }
        create("local") {
            from(files("gradle/dep.versions.toml"))
        }
    }
}

rootProject.name = "java-library"

include(
    "messaging:messaging-bom",
    "messaging:messaging-core",
    "messaging:messaging-rabbitmq",
    "messaging:messaging-spring",
    "messaging:messaging-flyway",
    "pagination:pagination-bom",
    "pagination:pagination-core",
    "pagination:pagination-spring",
    "openapi:openapi-springdoc",
    "pagination:pagination-jdsl",
    "selector:selector-bom",
    "selector:selector-core",
    "selector:selector-jdsl",
    "selector:selector-spring",
    "projector:projector-bom",
    "projector:projector-core",
    "projector:projector-spring",
    "identifiers:identifiers-bom",
    "identifiers:identifiers-core",
)
