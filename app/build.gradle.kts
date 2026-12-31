plugins { id("com.android.application"); id("org.jetbrains.kotlin.plugin.compose") }

if (file("google-services.json").exists()) {
    apply(plugin = "com.google.gms.google-services")
}

val appVersion = (findProperty("appVersion") as String?) ?: "1.0"
val appVersionCode = (findProperty("appVersionCode") as String?)?.toIntOrNull() ?: 10
val appVersionSuffix = (findProperty("appVersionSuffix") as String?) ?: ""

android {
    namespace = "com.movietogether.app"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "com.movietogether.app"
        minSdk = 26
        // The speech library is native code: 32-bit x86 phones no longer exist.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersion + appVersionSuffix
    }

    buildFeatures { compose = true }
    buildTypes {
        getByName("debug") { versionNameSuffix = "-debug" }
        getByName("release") {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    // The speech library is 10 MB for each kind of phone. Compressed, an update is a third of the
    // download, and the installed app is smaller too: Android unpacks only the one it needs.
    packaging { jniLibs { useLegacyPackaging = true } }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("dev.n2k02:theme:0.1.21")
    implementation("dev.n2k02:updater:0.1.54")
    implementation("androidx.compose.material3:material3:1.6.0-alpha03")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("androidx.media3:media3-exoplayer:1.11.2")
    implementation("androidx.media3:media3-ui:1.11.2")
    implementation("org.nanohttpd:nanohttpd-websocket:2.3.1")
    // Recognizes speech on the phone, for subtitles (Apache 2.0)
    implementation("com.alphacephei:vosk-android:0.3.75")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation(platform("com.google.firebase:firebase-bom:35.3.0"))
    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-database")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
}

 
// Shared updater compatibility contract: every Android build must use a pinned
// dev.n2k02:updater version >= 0.1.19. This task is also available standalone.
val verifySharedUpdaterVersion = tasks.register("verifySharedUpdaterVersion") {
    group = "verification"
    description = "Reject missing, dynamic, or outdated shared Android updater dependencies"
    doLast {
        val updaterDependencies = configurations
            .filter { it.name == "implementation" || it.name == "api" || it.name.endsWith("Implementation") }
            .flatMap { it.dependencies }
            .filter { it.group == "dev.n2k02" && it.name == "updater" }
        check(updaterDependencies.isNotEmpty()) {
            "Missing dev.n2k02:updater dependency. Require a pinned version >= 0.1.19."
        }
        updaterDependencies.forEach { dependency ->
            val version = dependency.version ?: error("dev.n2k02:updater must have a pinned version >= 0.1.19")
            val segments = version.split('.').map { it.toIntOrNull() }
            check(segments.size >= 3 && segments.all { it != null }) {
                "dev.n2k02:updater:$version is not a pinned numeric release version."
            }
            val different = segments.filterNotNull().zip(listOf(0, 1, 19))
                .firstOrNull { (actual, minimum) -> actual != minimum }
            check(different == null || different.first > different.second) {
                "dev.n2k02:updater:$version is outdated; require >= 0.1.19."
            }
        }
    }
}
// preBuild precedes both release and debug APK builds; check covers verification.
tasks.matching { it.name == "preBuild" || it.name == "check" }.configureEach {
    dependsOn(verifySharedUpdaterVersion)
}

// Check the *resolved* Material 3 implementation, not just the requested dependency.
val verifyComposeMaterial3RuntimeAbi = tasks.register("verifyComposeMaterial3RuntimeAbi") {
    group = "verification"
    description = "Check resolved Material 3 ABI and published shared pins on compile/runtime classpaths"
    doLast {
        val expected = "1.6.0-alpha03"
        listOf("debugCompileClasspath", "debugRuntimeClasspath", "releaseCompileClasspath", "releaseRuntimeClasspath").forEach { name ->
            val resolved = configurations.getByName(name).incoming.resolutionResult.allComponents
                .mapNotNull { it.moduleVersion }
            val modules = resolved.filter { it.group == "androidx.compose.material3" && it.name in setOf("material3", "material3-android") }
            check(modules.isNotEmpty() && modules.all { it.version == expected }) {
                "$name resolves Material 3 $modules, expected $expected (runtime ABI mismatch)"
            }
            mapOf("theme" to "0.1.21", "updater" to "0.1.54").forEach { (artifact, version) ->
                val actual = resolved.filter { it.group == "dev.n2k02" && it.name == artifact }
                check(actual.isNotEmpty() && actual.all { it.version == version }) {
                    "$name resolves dev.n2k02:$artifact $actual, expected $version"
                }
                logger.lifecycle("$name resolved dev.n2k02:$artifact:$version")
            }
        }
    }
}
tasks.matching { it.name == "preBuild" || it.name == "check" }.configureEach {
    dependsOn(verifyComposeMaterial3RuntimeAbi)
}


// Rust byte-range parsing is compiled for the same three ABIs as the existing native speech
// library. The generated .so directories are build outputs, never checked into Git.
val rangeRustRoot = rootProject.file("rust/http-range")
val rangeRustOutput = layout.buildDirectory.dir("generated/rust/http-range/jniLibs")
val buildRustRange = tasks.register<Exec>("buildRustRange") {
    inputs.files(fileTree(rangeRustRoot) {
        include("Cargo.toml", "Cargo.lock", "rust-toolchain.toml", "src/**", "build-android.py")
    })
    outputs.dir(rangeRustOutput)
    commandLine("python3", rangeRustRoot.resolve("build-android.py"), rangeRustOutput.get().asFile)
}
// AGP 9.5.3 sourceSets requires a concrete File, not a Directory provider.
android.sourceSets.getByName("main").jniLibs.srcDir(rangeRustOutput.get().asFile)
tasks.matching {
    it.name == "preBuild" || it.name.endsWith("JniLibFolders") || it.name.endsWith("NativeLibs")
}.configureEach { dependsOn(buildRustRange) }

// Real host JVM/JNI tests compare against the unchanged Kotlin fallback. They do not silently
// skip just because the Android library can't be loaded on a desktop.
val rangeHostOutput = layout.buildDirectory.dir("generated/rust/http-range/host")
val buildRustRangeHost = tasks.register<Exec>("buildRustRangeHost") {
    inputs.files(fileTree(rangeRustRoot) { include("Cargo.toml", "Cargo.lock", "rust-toolchain.toml", "src/**") })
    outputs.dir(rangeHostOutput)
    workingDir(rangeRustRoot)
    commandLine("cargo", "build", "--locked", "--release", "--target-dir", rangeHostOutput.get().asFile)
}
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    dependsOn(buildRustRangeHost)
    systemProperty("java.library.path", rangeHostOutput.get().asFile.resolve("release").absolutePath)
    testLogging.showStandardStreams = true
}
