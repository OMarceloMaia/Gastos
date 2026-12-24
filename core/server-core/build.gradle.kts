plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(project(":core:contracts"))
    api(libs.ktor.server.core)
    api(libs.coroutines.core)
    implementation(libs.sqlite.jdbc)

    testImplementation(kotlin("test"))
}

tasks.test { useJUnitPlatform() }
