plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

application {
    mainClass = "gastos.app.MainKt"
}

dependencies {
    implementation(project(":core:contracts"))
    implementation(project(":core:server-core"))
    implementation(project(":features:identity:identity-server"))
    implementation(project(":features:spaces:spaces-server"))
    implementation(project(":features:ledger:ledger-server"))
    implementation(project(":features:backup:backup-server"))

    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.server.compression)
    implementation(libs.ktor.server.rate.limit)
    implementation(libs.ktor.server.status.pages)
    implementation(libs.ktor.serialization.json)
    runtimeOnly(libs.logback)

    testImplementation(kotlin("test"))
    testImplementation(libs.ktor.server.test.host)
}

tasks.test { useJUnitPlatform() }

// In development, data and web files live in paths relative to the project root.
tasks.named<JavaExec>("run") {
    workingDir = rootDir
    environment("WEB_DIR", "apps/web/build/dist/wasmJs/productionExecutable")
}
