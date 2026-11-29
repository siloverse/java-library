plugins {
    id("io.github.siloverse.jvm-library")
}

dependencies {
    api(project(":messaging:messaging-core"))

    api(local.amqp.client)
    api(local.slf4j.api)

    testImplementation(local.assertj.core)
    testImplementation(libs.testcontainers.rabbitmq)

    testRuntimeOnly(local.logback.classic)
}
