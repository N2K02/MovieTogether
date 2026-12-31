import java.security.MessageDigest
import java.io.File
import java.util.zip.ZipFile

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

// Exact independently verified optional ARNE LAN artifact and Linux-only test fixture.
val arneLanVersion = "0.1.0-exp-c4bc3bba1919"
val arneLanAarSha256 = "9d1a26b69d64b9d28d52b8d75e6a9c1be2017103bcea3142f2b18afd73e76e1d"
val arneLanHostSha256 = "4ea4bde86a8f27167375e42f8b8abb29651fe844fdd57d261a3c6f2ed838205b"
val arneLanHostFixture = configurations.create("arneLanHostFixture") {
    isCanBeResolved = true
    isCanBeConsumed = false
    isTransitive = false
}
dependencies {
    implementation("dev.n2k02:theme:0.1.21")
    implementation("dev.n2k02:updater:0.1.54")
    implementation("dev.n2k02:networkcore-lan:$arneLanVersion")
    add(arneLanHostFixture.name, "dev.n2k02:networkcore-lan-host-linux-x86_64:$arneLanVersion@jar")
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
            check(resolved.none { it.group == "dev.n2k02" && it.name == "networkcore-lan-host-linux-x86_64" }) {
                "$name must not resolve the test-only ARNE LAN host fixture"
            }
            val modules = resolved.filter { it.group == "androidx.compose.material3" && it.name in setOf("material3", "material3-android") }
            check(modules.isNotEmpty() && modules.all { it.version == expected }) {
                "$name resolves Material 3 $modules, expected $expected (runtime ABI mismatch)"
            }
            mapOf("theme" to "0.1.21", "updater" to "0.1.54", "networkcore-lan" to arneLanVersion).forEach { (artifact, version) ->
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


// The original checked parser is now published as a small optional shared AAR.
// Verify the original external AAR, not AGP's transformed variant artifacts.
fun sha256ArneLan(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { stream ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = stream.read(buffer)
            if (n < 0) break
            if (n > 0) digest.update(buffer, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
val verifyArneLanArtifact = tasks.register("verifyArneLanArtifact") {
    group = "verification"
    description = "Verify exact ARNE LAN package digest before Android builds"
    doLast {
        val dependency = project.dependencies.create("dev.n2k02:networkcore-lan:$arneLanVersion@aar")
        val artifact = project.configurations.detachedConfiguration(dependency).apply { isTransitive = false }.singleFile
        check(sha256ArneLan(artifact) == arneLanAarSha256) { "ARNE LAN AAR checksum mismatch" }
        logger.lifecycle("Verified ARNE LAN AAR $arneLanVersion SHA-256")
    }
}
tasks.matching { it.name == "preBuild" || it.name == "check" }.configureEach {
    dependsOn(verifyArneLanArtifact)
}

// Use exact test-only host JNI bytes verified by shared library CI. Do not put this
// fixture on the app's compile/runtime classpaths or package it into any APK.
val arneLanHostDir = layout.buildDirectory.dir("generated/arne-lan/host")
val unpackArneLanHost = tasks.register("unpackArneLanHost") {
    inputs.files(arneLanHostFixture)
    inputs.property("hostDigest", arneLanHostSha256)
    outputs.dir(arneLanHostDir)
    doLast {
        check(System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
            System.getProperty("os.arch") in setOf("amd64", "x86_64")) {
            "Actual ARNE LAN JNI host tests require Linux x86_64; use the app CI"
        }
        val fixture = arneLanHostFixture.singleFile
        check(sha256ArneLan(fixture) == arneLanHostSha256) { "ARNE LAN host fixture checksum mismatch" }
        val name = "libn2k02_networkcore_lan.so"
        ZipFile(fixture).use { archive ->
            val entries = archive.entries().asSequence().toList()
            val native = entries.filter { it.name == name }
            check(native.size == 1 && !native.single().isDirectory &&
                native.single().size in 1L..65536L) { "Invalid ARNE host fixture" }
            val destination = arneLanHostDir.get().asFile.resolve(name)
            destination.parentFile.mkdirs()
            val bytes = archive.getInputStream(native.single()).use { it.readNBytes(65537) }
            check(bytes.size.toLong() == native.single().size && bytes.size <= 65536) { "Invalid native payload length" }
            destination.writeBytes(bytes)
        }
    }
}
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    dependsOn(unpackArneLanHost)
    systemProperty("java.library.path", arneLanHostDir.get().asFile.absolutePath)
    jvmArgs("-Xcheck:jni")
    testLogging.showStandardStreams = true
}
