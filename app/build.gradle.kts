import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
}

group = "dev.emufleet"
version = "0.1.0"

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.kotlinx.coroutines.swing)

    testImplementation(libs.kotlin.test)
    testImplementation(libs.junit)
}

compose.desktop {
    application {
        mainClass = "dev.emufleet.MainKt"

        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Exe)
            packageName = "EmuFleet"
            packageVersion = "0.1.0"
            description = "Multi-instance launcher for the Android Emulator"
            vendor = "EmuFleet"
            windows {
                menuGroup = "EmuFleet"
                shortcut = true
                dirChooser = true
            }
        }
    }
}
