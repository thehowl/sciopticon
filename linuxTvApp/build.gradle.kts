plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.compose.compiler)
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

dependencies {
    implementation(project(":shared"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(libs.koin.core)
    implementation(libs.lifecycle.viewmodel.kmp)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.zxing.core)
    implementation(libs.vlcj)
    implementation(libs.jna.jpms)
    implementation(libs.jna.platform.jpms)
    implementation(libs.bouncycastle.tls)
    implementation(libs.jmdns)
}

val releaseVersion = rootProject.file("VERSION").readText().trim()
val controllerImages by tasks.registering(Exec::class) {
    val script = rootProject.file("scripts/build-controller-images.sh")
    val output = layout.buildDirectory.dir("controller-images").get().asFile
    inputs.file(script)
    outputs.dir(output)
    environment("OFFLINE", gradle.startParameter.isOffline.toString())
    commandLine("bash", script, output, gradle.gradleUserHomeDir.resolve("caches/sciopticon-controllers"))
}
tasks.processResources {
    from(controllerImages)
    from("assets") { include("icon.png") }
    from(rootProject.file("VERSION"))
}

tasks.withType<JavaExec>().matching { it.name == "run" }.configureEach {
    systemProperty("silo.debug", "true")
}

compose.desktop {
    application {
        mainClass = "org.siloserver.silo.linux.MainKt"
        nativeDistributions {
            targetFormats(org.jetbrains.compose.desktop.application.dsl.TargetFormat.Deb)
            packageName = "sciopticon"
            packageVersion = releaseVersion
            description = "Sciopticon — a controller-first Linux client for Silo"
            modules("jdk.httpserver", "jdk.unsupported", "jdk.crypto.ec", "jdk.localedata", "java.management", "java.naming", "java.sql")
            vendor = "Sciopticon contributors"
            licenseFile.set(rootProject.file("LICENSE"))
            linux {
                shortcut = true
                appCategory = "video"
                menuGroup = "AudioVideo"
                iconFile.set(project.file("assets/icon.png"))
            }
        }
    }
}

// SteamOS can run an unpacked app image from the user's home directory.
tasks.register<Tar>("packageLinuxTar") {
    group = "distribution"
    description = "Archive Sciopticon, Java and mpv. Run scripts/bundle-player.sh first."
    dependsOn("createDistributable")
    val player = layout.buildDirectory.dir("player")
    inputs.file(player.map { it.file("mpv") }).withPropertyName("bundledPlayer")
    archiveFileName.set("sciopticon-$releaseVersion-linux-x64.tar.gz")
    compression = Compression.GZIP
    into("sciopticon-linux-x64") {
        from(layout.buildDirectory.dir("compose/binaries/main/app/sciopticon"))
        from(rootProject.files("LICENSE", "THIRD_PARTY_NOTICES.md", "TRADEMARK.md", "README.md", "VERSION"))
        from(rootProject.files("scripts/run-sciopticon.sh", "scripts/sciopticon"))
        from("assets") { into("assets") }
        from(player) { into("resources/player") }
        from(rootProject.file("scripts/install-sciopticon.sh")) { into("resources") }
    }
}

// jpackage's ldd scan cannot see the libraries opened at runtime via JNA.
// Compose 1.7 does not expose jpackage's --linux-package-deps switch.
tasks.matching { it.name == "packageDeb" }.configureEach {
    doLast {
        val deb = outputs.files.asFileTree.single { it.extension == "deb" }
        val root = temporaryDir.resolve("package")
        root.deleteRecursively()
        providers.exec { commandLine("dpkg-deb", "--raw-extract", deb, root) }.result.get()
        val control = root.resolve("DEBIAN/control")
        control.writeText(control.readText().replace(
            "Depends: ", "Recommends: mpv\nDepends: libsecret-1-0, libvlc5, vlc-plugin-base, vlc-plugin-video-output, "
        ))
        providers.exec {
            commandLine("dpkg-deb", "--root-owner-group", "--build", root, deb)
        }.result.get()
        root.deleteRecursively()
    }
}
