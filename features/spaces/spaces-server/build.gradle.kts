plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(project(":core:server-core"))

    testImplementation(kotlin("test"))
}

tasks.test { useJUnitPlatform() }
