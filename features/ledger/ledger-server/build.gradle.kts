plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(project(":core:server-core"))
    implementation(project(":core:model"))

    testImplementation(kotlin("test"))
}

tasks.test { useJUnitPlatform() }
