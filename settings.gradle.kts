pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "gastos"

include(
    ":core:model",
    ":core:contracts",
    ":core:server-core",
    ":features:identity:identity-server",
    ":features:spaces:spaces-server",
    ":features:ledger:ledger-server",
    ":features:backup:backup-server",
    ":apps:server",
    ":apps:web",
)
