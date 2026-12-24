plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(libs.ktor.server.core)
    api(libs.coroutines.core)
    implementation(libs.sqlite.jdbc)

    testImplementation(kotlin("test"))
}

tasks.test { useJUnitPlatform() }
