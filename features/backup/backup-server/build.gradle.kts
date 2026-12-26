plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    api(project(":core:server-core"))
    implementation(project(":core:model"))

    testImplementation(kotlin("test"))
}

tasks.test { useJUnitPlatform() }
