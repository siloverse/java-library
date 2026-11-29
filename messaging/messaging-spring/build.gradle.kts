plugins {
    id("io.github.siloverse.jvm-library")
}

dependencies {
    api(project(":messaging:messaging-core"))

    api(local.slf4j.api)
    api(local.jackson.databind)

    implementation(local.micrometer.core)
    implementation(local.micrometer.tracing)
    implementation(local.spring.aop)
    implementation(local.spring.beans)
    implementation(local.spring.context)
    implementation(local.spring.jdbc)

    testImplementation(project(":messaging:messaging-rabbitmq"))

    testImplementation(local.assertj.core)
    testImplementation(local.micrometer.tracing.test)
    testImplementation(local.jakarta.annotation.api)
    testImplementation(local.spring.tx)
    testImplementation(libs.testcontainers.postgresql)
    testImplementation(libs.testcontainers.rabbitmq)

    testRuntimeOnly(local.slf4j.simple)
    testRuntimeOnly(local.postgresql)
}
