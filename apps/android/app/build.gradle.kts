plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

import java.io.File
import java.util.Properties

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) {
        keystorePropsFile.inputStream().use { load(it) }
    }
}

val localPropsFile = rootProject.file("local.properties")
val localProps = Properties().apply {
    if (localPropsFile.exists()) {
        localPropsFile.inputStream().use { load(it) }
    }
}

val allAndroidAbis = mapOf(
    "arm64-v8a" to Triple("aarch64-linux-android", "aarch64-linux-android24-clang", "CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER"),
    "armeabi-v7a" to Triple("armv7-linux-androideabi", "armv7a-linux-androideabi24-clang", "CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER"),
    "x86_64" to Triple("x86_64-linux-android", "x86_64-linux-android24-clang", "CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER")
)

val requestedAbis = providers.gradleProperty("nexsendAbi").orNull
    ?.split(',')
    ?.map { it.trim() }
    ?.filter { it.isNotEmpty() }

val allowUnsignedOrDebugRelease = providers.gradleProperty("allowUnsignedOrDebugRelease")
    .map { it.equals("true", ignoreCase = true) }
    .getOrElse(false)

android {
    namespace = "app.nexsend"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.nexsend"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "0.1.1"

        // Package only the ABIs the Rust engine is built for. Without a filter, libraries that
        // ship an x86 build would put a lib/x86 folder in the APK with no engine in it, and the
        // app would install on a 32-bit x86 device and then fail to start.
        ndk {
            abiFilters += requestedAbis?.takeIf { it.isNotEmpty() } ?: allAndroidAbis.keys
        }
    }

    signingConfigs {
        if (keystorePropsFile.exists() && keystoreProps.getProperty("storeFile") != null) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.findByName("release")
                ?: if (allowUnsignedOrDebugRelease) signingConfigs.getByName("debug") else null
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        // ScreenGalleryTest renders the Compose screens on the JVM (Robolectric native graphics),
        // which needs the merged resources (fonts, themes) on the unit-test classpath.
        unitTests.isIncludeAndroidResources = true
        unitTests.all { test ->
            test.maxHeapSize = "1024m"
            // Render through the hardware pipeline so shadows and elevation are drawn.
            test.systemProperty("robolectric.pixelCopyRenderMode", "hardware")
            // The gallery writes only from the debug variant; elsewhere the test skips itself.
            if (test.name == "testDebugUnitTest") {
                val galleryDir = layout.buildDirectory.dir("gallery").get().asFile
                test.systemProperty("gallery.outputDir", galleryDir.absolutePath)
                // Deleting build/gallery makes the task run again instead of reporting UP-TO-DATE.
                test.outputs.dir(galleryDir)
                // -Pgallery=..., -Pgallery.width=... and the other -Pgallery.* switches reach the test.
                project.properties
                    .filterKeys { it == "gallery" || it.startsWith("gallery.") }
                    .forEach { (key, value) ->
                        if (value != null) test.systemProperty(key, value.toString())
                    }
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

val hasReleaseKeystore = keystorePropsFile.exists() && keystoreProps.getProperty("storeFile") != null

tasks.matching {
    it.name.equals("preReleaseBuild", ignoreCase = true) ||
        it.name.equals("assembleRelease", ignoreCase = true) ||
        it.name.equals("bundleRelease", ignoreCase = true)
}.configureEach {
    doFirst {
        if (!hasReleaseKeystore && !allowUnsignedOrDebugRelease) {
            throw GradleException(
                "Release keystore (keystore.properties) is missing. Configure release signing keys or pass -PallowUnsignedOrDebugRelease=true for local non-production builds."
            )
        }
    }
}

fun resolveAndroidNdkDir(): File? {
    val candidates = buildList {
        System.getenv("ANDROID_NDK_HOME")?.takeIf { it.isNotBlank() }?.let { add(File(it)) }
        System.getenv("ANDROID_NDK_ROOT")?.takeIf { it.isNotBlank() }?.let { add(File(it)) }
        localProps.getProperty("ndk.dir")?.takeIf { it.isNotBlank() }?.let { add(File(it)) }
        val sdkDir = localProps.getProperty("sdk.dir")?.takeIf { it.isNotBlank() }
            ?: System.getenv("ANDROID_HOME")
            ?: System.getenv("ANDROID_SDK_ROOT")
        if (!sdkDir.isNullOrBlank()) {
            val ndkRoot = File(sdkDir, "ndk")
            if (ndkRoot.isDirectory) {
                ndkRoot.listFiles()
                    ?.filter { it.isDirectory }
                    ?.sortedByDescending { it.name }
                    ?.forEach { add(it) }
            }
            add(File(sdkDir, "ndk-bundle"))
        }
    }
    return candidates.firstOrNull { File(it, "toolchains/llvm/prebuilt").isDirectory }
}

fun hasCargoNdkOnPath(isWindows: Boolean): Boolean {
    val exeName = if (isWindows) "cargo-ndk.exe" else "cargo-ndk"
    val pathDirs = System.getenv("PATH").orEmpty().split(File.pathSeparator)
    return pathDirs.any { dir -> dir.isNotBlank() && File(dir, exeName).isFile }
}

/**
 * Starts the process and copies its output into the build log until it ends.
 *
 * `inheritIO()` is not used here: in a forked Gradle daemon nothing reads the inherited pipe,
 * so a talkative child such as cargo blocks as soon as the pipe is full and the build hangs.
 */
fun startForwardingOutput(builder: ProcessBuilder): Process {
    val proc = builder.redirectErrorStream(true).start()
    proc.inputStream.bufferedReader().useLines { lines -> lines.forEach { println(it) } }
    return proc
}

tasks.register("buildRustJniLibs") {
    group = "rust"
    description = "Cross-compiles crates/nexsend-ffi into src/main/jniLibs/{arm64-v8a,armeabi-v7a,x86_64}/libnexsend_ffi.so"

    val skipRustBuild = providers.gradleProperty("skipRustBuild")
        .map { it.equals("true", ignoreCase = true) }
        .orElse(false)
    val offlineMode = gradle.startParameter.isOffline
    val workspaceRoot = rootProject.projectDir.parentFile.parentFile
    val jniLibsRoot = project.file("src/main/jniLibs")
    val selectedAbis = requestedAbis?.filter { allAndroidAbis.containsKey(it) }
        ?.takeIf { it.isNotEmpty() }
        ?: allAndroidAbis.keys.toList()

    doLast {
        if (skipRustBuild.get()) {
            logger.lifecycle("Skipping Rust JNI build (-PskipRustBuild=true); verifying prebuilt jniLibs...")
            for (abi in selectedAbis) {
                val soFile = File(jniLibsRoot, "$abi/libnexsend_ffi.so")
                check(soFile.isFile && soFile.length() > 0L) {
                    "Missing prebuilt native library at ${soFile.absolutePath} while -PskipRustBuild=true"
                }
            }
            return@doLast
        }

        val isWindows = System.getProperty("os.name").lowercase().contains("win")
        val cargoBin = if (isWindows) {
            val userHome = System.getProperty("user.home").orEmpty()
            File(userHome, ".cargo/bin/cargo.exe").takeIf { it.isFile }?.absolutePath ?: "cargo"
        } else {
            val userHome = System.getProperty("user.home").orEmpty()
            File(userHome, ".cargo/bin/cargo").takeIf { it.isFile }?.absolutePath ?: "cargo"
        }

        val ndkDir = resolveAndroidNdkDir()
            ?: throw GradleException(
                "Android NDK not found. Set ANDROID_NDK_HOME or install NDK under sdk.dir/ndk (or pass -PskipRustBuild=true when jniLibs are prebuilt)."
            )

        val cargoTargetDir = System.getenv("CARGO_TARGET_DIR")
            ?.takeIf { it.isNotBlank() }
            ?.let { File(it) }
            ?: File(workspaceRoot, "target")

        if (hasCargoNdkOnPath(isWindows)) {
            val cmd = mutableListOf(cargoBin, "ndk", "--platform", "24")
            for (abi in selectedAbis) {
                cmd.add("-t")
                cmd.add(abi)
            }
            cmd.addAll(listOf("-o", jniLibsRoot.absolutePath, "build", "-p", "nexsend-ffi", "--release"))
            if (offlineMode) cmd.add("--offline")

            val proc = ProcessBuilder(cmd)
                .directory(workspaceRoot)
                .apply {
                    environment()["ANDROID_NDK_HOME"] = ndkDir.absolutePath
                    environment()["CARGO_TARGET_DIR"] = cargoTargetDir.absolutePath
                }
                .let(::startForwardingOutput)
            val code = proc.waitFor()
            if (code != 0) {
                throw GradleException("cargo ndk build failed with exit code $code")
            }
        } else {
            val prebuiltRoot = File(ndkDir, "toolchains/llvm/prebuilt")
            val hostToolchainBin = prebuiltRoot.listFiles()
                ?.firstOrNull { it.isDirectory && File(it, "bin").isDirectory }
                ?.let { File(it, "bin") }
                ?: throw GradleException("No LLVM prebuilt toolchain bin found under ${prebuiltRoot.absolutePath}")

            for (abi in selectedAbis) {
                val (rustTriple, clangPrefix, linkerEnvKey) = allAndroidAbis.getValue(abi)
                val clangWrapper = if (isWindows) {
                    File(hostToolchainBin, "$clangPrefix.cmd").takeIf { it.isFile }
                        ?: File(hostToolchainBin, "$clangPrefix.exe")
                } else {
                    File(hostToolchainBin, clangPrefix)
                }
                if (!clangWrapper.isFile) {
                    throw GradleException("NDK clang linker not found at ${clangWrapper.absolutePath}")
                }

                val cmd = mutableListOf(
                    cargoBin,
                    "build",
                    "--manifest-path",
                    File(workspaceRoot, "Cargo.toml").absolutePath,
                    "-p",
                    "nexsend-ffi",
                    "--target",
                    rustTriple,
                    "--release"
                )
                if (offlineMode) cmd.add("--offline")

                val envSafeTriple = rustTriple.replace('-', '_')
                val llvmAr = File(hostToolchainBin, if (isWindows) "llvm-ar.exe" else "llvm-ar")

                logger.lifecycle("Building libnexsend_ffi.so for $abi ($rustTriple)...")
                val proc = ProcessBuilder(cmd)
                    .directory(workspaceRoot)
                    .apply {
                        environment()["ANDROID_NDK_HOME"] = ndkDir.absolutePath
                        environment()["CARGO_TARGET_DIR"] = cargoTargetDir.absolutePath
                        environment()[linkerEnvKey] = clangWrapper.absolutePath
                        environment()["CC_$envSafeTriple"] = clangWrapper.absolutePath
                        if (llvmAr.isFile) {
                            environment()["AR_$envSafeTriple"] = llvmAr.absolutePath
                        }
                    }
                    .let(::startForwardingOutput)
                val code = proc.waitFor()
                if (code != 0) {
                    throw GradleException("cargo build for $rustTriple failed with exit code $code")
                }

                val builtSo = File(cargoTargetDir, "$rustTriple/release/libnexsend_ffi.so")
                if (!builtSo.isFile) {
                    throw GradleException("Expected Rust shared library missing at ${builtSo.absolutePath}")
                }
                val dstSo = File(jniLibsRoot, "$abi/libnexsend_ffi.so")
                dstSo.parentFile.mkdirs()
                builtSo.copyTo(dstSo, overwrite = true)
            }
        }
    }
}

composeCompiler {
    stabilityConfigurationFile = layout.projectDirectory.file("compose-stability.conf")
}

tasks.matching { it.name == "preBuild" }.configureEach {
    dependsOn("buildRustJniLibs")
}

configurations.configureEach {
    resolutionStrategy {
        force(
            "androidx.fragment:fragment:1.7.1",
            "androidx.fragment:fragment-ktx:1.7.1",
            "androidx.appcompat:appcompat:1.7.1",
            "androidx.appcompat:appcompat-resources:1.7.1",
            "androidx.lifecycle:lifecycle-livedata:2.7.0",
            "androidx.lifecycle:lifecycle-livedata-core:2.7.0",
            "androidx.lifecycle:lifecycle-livedata-core-ktx:2.7.0",
            "androidx.lifecycle:lifecycle-viewmodel:2.7.0",
            "androidx.lifecycle:lifecycle-viewmodel-ktx:2.7.0",
            "androidx.lifecycle:lifecycle-viewmodel-savedstate:2.7.0"
        )
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation(platform("androidx.compose:compose-bom:2024.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.3")
    implementation("androidx.camera:camera-core:1.5.3")
    implementation("androidx.camera:camera-camera2:1.5.3")
    implementation("androidx.camera:camera-lifecycle:1.5.3")
    implementation("androidx.camera:camera-view:1.5.3")
    implementation("com.google.zxing:core:3.5.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    testImplementation("junit:junit:4.13.2")
    // JVM screenshot and text-overflow harness (ScreenGalleryTest). Test classpath only.
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.43.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.test:core:1.6.1")
}

// Robolectric downloads the Android system it runs on by itself, once per test and without a second
// try, and that fails now and then on the build servers. There Gradle fetches and caches it instead.
if (System.getenv("CI") != null) {
    // The versions that Robolectric 4.14.1 uses for the SDKs 34 and 35 named in the tests. Each is
    // resolved on its own, because Gradle would keep only the newer of the two.
    val robolectricSystem = listOf("14-robolectric-10818077-i7", "15-robolectric-12650502-i7").map { version ->
        configurations.detachedConfiguration(
            dependencies.create("org.robolectric:android-all-instrumented:$version")
        ).apply { isTransitive = false }
    }
    val collectRobolectricSystem = tasks.register<Sync>("collectRobolectricSystem") {
        from(*robolectricSystem.toTypedArray())
        into(layout.buildDirectory.dir("robolectric"))
    }
    tasks.withType<Test>().configureEach {
        dependsOn(collectRobolectricSystem)
        systemProperty("robolectric.offline", "true")
        systemProperty("robolectric.dependency.dir", layout.buildDirectory.dir("robolectric").get().asFile.absolutePath)
    }
}
