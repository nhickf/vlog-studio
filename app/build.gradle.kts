import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose)
}

kotlin { jvmToolchain(21) }

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation(libs.coroutines.swing)
    implementation(libs.serialization.json)
    implementation(libs.opencv)
    testImplementation(kotlin("test"))
}

val appVersion = (findProperty("appVersion") as String?) ?: "1.0.0"

compose.desktop {
    application {
        mainClass = "studio.vlog.MainKt"
        jvmArgs += listOf("-Xmx4g")
        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Exe)
            packageName = "Vlog Studio"
            packageVersion = appVersion
            description = "Edit POV / ASMR vlogs, Shorts and Reels with ffmpeg"
            vendor = "Nhick Flores"
            modules("java.net.http", "java.desktop")
            windows {
                menu = true
                shortcut = true
                dirChooser = true
                perUserInstall = true
                menuGroup = "Vlog Studio"
                upgradeUuid = "6b0f7a52-3c7e-4c2b-9a8e-5d3f1e2a9c41"
            }
        }
    }
}

tasks.test { useJUnitPlatform() }
