plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    implementation(project(":core:contracts"))
    api(project(":core:server-core"))
    implementation(libs.ktor.server.rate.limit)

    testImplementation(kotlin("test"))
}

tasks.test { useJUnitPlatform() }
