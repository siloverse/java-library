plugins {
    id("io.github.siloverse.jvm-library")
}

dependencies {
    api(local.slf4j.api)

    testImplementation(local.assertj.core)

    testRuntimeOnly(local.logback.classic)
}
