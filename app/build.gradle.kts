import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.protobuf)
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

    // gRPC client for the emulator's controller API (screen streaming and input).
    implementation(libs.grpc.okhttp)
    implementation(libs.grpc.protobuf)
    implementation(libs.grpc.stub)
    implementation(libs.grpc.kotlin.stub)
    implementation(libs.protobuf.kotlin)
    compileOnly(libs.javax.annotation)

    testImplementation(libs.kotlin.test)
    testImplementation(libs.junit)
}

/**
 * Generates Kotlin gRPC stubs from `src/main/proto/emulator_controller.proto`,
 * the public API the Android Emulator exposes when started with `-grpc`.
 */
protobuf {
    protoc { artifact = libs.protobuf.protoc.get().toString() }
    plugins {
        create("grpc") { artifact = libs.grpc.protoc.java.get().toString() }
        create("grpckt") { artifact = libs.grpc.protoc.kotlin.get().toString() + ":jdk8@jar" }
    }
    generateProtoTasks {
        all().forEach { task ->
            task.plugins {
                create("grpc")
                create("grpckt")
            }
            task.builtins { create("kotlin") }
        }
    }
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
