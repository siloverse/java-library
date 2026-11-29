plugins {
    id("io.github.siloverse.jvm-library")
}

dependencies {
    api(local.flyway.core)

    implementation(project(":messaging:messaging-spring"))

    runtimeOnly(local.flyway.postgresql)

    testImplementation(local.assertj.core)
    testImplementation(libs.testcontainers.postgresql)

    testImplementation(local.postgresql)
    testRuntimeOnly(local.logback.classic)
}
