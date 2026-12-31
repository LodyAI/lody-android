import com.google.firebase.crashlytics.buildtools.gradle.CrashlyticsExtension
import com.google.gms.googleservices.GoogleServicesTask
import java.io.File
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.google.services) apply false
    alias(libs.plugins.firebase.crashlytics) apply false
}

val crashlytics = providers.gradleProperty("lody.crashlytics").orNull == "true"
val firebaseOptions = listOf("APP_ID", "API_KEY", "PROJECT_ID", "SENDER_ID").associateWith {
    providers.gradleProperty("LODY_FIREBASE_$it").getOrElse("")
}
if (crashlytics) {
    require(firebaseOptions.values.all { it.isNotBlank() }) {
        "Crashlytics requires all four LODY_FIREBASE_* client properties"
    }
    apply(plugin = "com.google.gms.google-services")
    apply(plugin = "com.google.firebase.crashlytics")

    // Share the exact same public client options as FCM. Do not stage the full CI secret.
    val clientJson = groovy.json.JsonOutput.toJson(mapOf(
        "project_info" to mapOf(
            "project_id" to firebaseOptions.getValue("PROJECT_ID"),
            "project_number" to firebaseOptions.getValue("SENDER_ID"),
        ),
        "client" to listOf(mapOf(
            "client_info" to mapOf(
                "mobilesdk_app_id" to firebaseOptions.getValue("APP_ID"),
                "android_client_info" to mapOf("package_name" to "ai.lody.android"),
            ),
            "api_key" to listOf(mapOf("current_key" to firebaseOptions.getValue("API_KEY"))),
        )),
    ))
    val clientFile = layout.buildDirectory.file("generated/firebase/release/google-services.json")
    val writeClient = tasks.register("writeReleaseFirebaseClient") {
        inputs.property("clientJson", clientJson)
        outputs.file(clientFile)
        doLast { clientFile.get().asFile.writeText(clientJson) }
    }
    androidComponents.onVariants { variant ->
        val name = variant.name.replaceFirstChar { it.uppercase() }
        tasks.named<GoogleServicesTask>("process${name}GoogleServices") {
            if (variant.buildType == "release") {
                dependsOn(writeClient)
                googleServicesJsonFiles.set(clientFile.map { listOf(it.asFile) })
            } else {
                enabled = false
            }
        }
    }
}

// Android Studio starts Gradle from the GUI session, whose PATH may omit Homebrew or nvm.
// Resolve node explicitly; an explicit lody.node wins over the common install locations.
val localProperties = Properties().apply {
    rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) }
}
val nodeExecutable = providers.gradleProperty("lody.node").orNull
    ?: localProperties.getProperty("lody.node")
    ?: listOf("/opt/homebrew/bin/node", "/usr/local/bin/node")
        .firstOrNull { File(it).canExecute() }
    ?: "node"

// Shared, non-executable .env.local parser; shell environment takes precedence.
val backendJson = providers.exec {
    commandLine(nodeExecutable, rootProject.file("../backend-config.mjs").absolutePath)
}.standardOutput.asText.get()
val backends = groovy.json.JsonSlurper().parseText(backendJson) as Map<*, *>

val mobileVersionName = providers.gradleProperty("mobileVersionName")
    .orElse(providers.environmentVariable("MOBILE_VERSION_NAME"))
    .orElse("0.1.0")
    .get()
    .trim()
require(mobileVersionName.isNotEmpty()) { "mobileVersionName must not be empty" }

val rawMobileVersionCode = providers.gradleProperty("mobileVersionCode")
    .orElse(providers.environmentVariable("MOBILE_VERSION_CODE"))
    .orElse("1")
    .get()
    .trim()
val mobileVersionCode = rawMobileVersionCode.toIntOrNull()
    ?.takeIf { it in 1..2_100_000_000 }
    ?: error("Invalid mobileVersionCode: $rawMobileVersionCode")

val androidKeystorePath = providers.environmentVariable("ANDROID_KEYSTORE_PATH").orNull?.trim().orEmpty()
val androidKeystorePassword = providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD").orNull.orEmpty()
val androidKeyAlias = providers.environmentVariable("ANDROID_KEY_ALIAS").orNull?.trim().orEmpty()
val androidKeyPassword = providers.environmentVariable("ANDROID_KEY_PASSWORD").orNull.orEmpty()
val signingInputs = listOf(androidKeystorePath, androidKeystorePassword, androidKeyAlias, androidKeyPassword)
val hasAndroidSigning = signingInputs.all { it.isNotEmpty() }
require(hasAndroidSigning || signingInputs.all { it.isEmpty() }) {
    "ANDROID_KEYSTORE_PATH, ANDROID_KEYSTORE_PASSWORD, ANDROID_KEY_ALIAS, and ANDROID_KEY_PASSWORD must either all be set or all be unset"
}
if (hasAndroidSigning) {
    require(File(androidKeystorePath).isFile) {
        "ANDROID_KEYSTORE_PATH does not point to an existing file"
    }
}

android {
    namespace = "app.lody.android"
    compileSdk = 37

    defaultConfig {
        applicationId = "ai.lody.android"
        // Public OAuth Web client ID, never a client secret. An explicit empty property disables Google clearly.
        val googleClient = providers.gradleProperty("LODY_GOOGLE_WEB_CLIENT_ID")
            .orElse("853929047386-vd1k5ashcs4i5pa66pa4iqbouk9ra57a.apps.googleusercontent.com").get()
        require(googleClient.matches(Regex("[A-Za-z0-9._-]*")))
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"$googleClient\"")
        for (key in listOf("CONVEX_URL", "CONVEX_SITE_URL", "CF_WORKER_URL", "STORAGE_SUFFIX", "POSTHOG_KEY", "POSTHOG_HOST")) {
            val name = if (key == "STORAGE_SUFFIX") "BACKEND_STORAGE_SUFFIX" else key
            buildConfigField("String", name, groovy.json.JsonOutput.toJson(backends[key] ?: ""))
        }
        buildConfigField("boolean", "STREAMS_WEBSOCKET", (backends["LORO_STREAMS_WS_ENABLED"] == "1").toString())
        minSdk = 26
        targetSdk = 36
        versionCode = mobileVersionCode
        versionName = mobileVersionName
        buildConfigField("String", "ONESIGNAL_APP_ID", "\"${providers.gradleProperty("LODY_ONESIGNAL_APP_ID").getOrElse("930dcd5c-3534-46aa-805d-f279f008f80b")}\"")
        // Public Firebase client options, never a service-account key.
        for ((key, value) in firebaseOptions) {
            buildConfigField("String", "FIREBASE_$key", groovy.json.JsonOutput.toJson(value))
        }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures { compose = true; buildConfig = true }

    testOptions { unitTests.isIncludeAndroidResources = true }

    signingConfigs {
        if (hasAndroidSigning) {
            create("release") {
                storeFile = File(androidKeystorePath)
                storePassword = androidKeystorePassword
                keyAlias = androidKeyAlias
                keyPassword = androidKeyPassword
            }
        }
    }

    buildTypes {
        create("m3e") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".m3e"
            versionNameSuffix = "-m3e-preview"
            matchingFallbacks += listOf("debug")
        }
        release {
            if (hasAndroidSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            if (crashlytics) {
                configure<CrashlyticsExtension> {
                    nativeSymbolUploadEnabled = true
                    unstrippedNativeLibsDir = file("src/main/jniLibs")
                }
            }
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets {
        for (type in buildTypes) {
            val adapter = if (type.name == "release" && crashlytics) "crashlytics" else "noCrashlytics"
            getByName(type.name).kotlin.directories.add("src/$adapter/kotlin")
        }
        getByName("main") {
            kotlin.directories.add("build/generated/uniffi/kotlin")
        }
        // Scope the pinned SDK to the requested build type. Local Rust builds use main.
        for (variant in listOf("debug", "release")) {
            val pinnedSdk = providers.gradleProperty("lody.${variant}RustSdk").orNull?.let { file(it) }
            // Different SDK roots contain the same relative Kotlin file. Track the root
            // as a value so a switch drops this variant's old UniFFI declarations.
            val compileTask = "compile${variant.replaceFirstChar { it.uppercase() }}Kotlin"
            tasks.configureEach {
                if (name == compileTask) inputs.property("pinnedRustSdk", pinnedSdk?.path.orEmpty())
            }
            pinnedSdk?.let { sdk ->
                getByName(variant) {
                    kotlin.directories.add("$sdk/uniffi")
                    jniLibs.directories.add("$sdk/jniLibs")
                }
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("dev.convex:android-convexmobile:0.9.0@aar") { isTransitive = true }
    implementation(libs.credentials)
    implementation(libs.credentials.play)
    implementation(libs.googleid)
    implementation(libs.browser)
    implementation(libs.onesignal)
    implementation(libs.firebase.messaging)
    if (crashlytics) {
        releaseImplementation(libs.firebase.crashlytics.ndk)
    }
    implementation(libs.okhttp)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.okhttp.tls)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.coil.network.cache.control)
    implementation(libs.coil.gif)
    implementation(libs.webkit)
    implementation(libs.window)
    implementation(libs.coroutines.android)
    implementation(libs.lifecycle.process)
    implementation(libs.lifecycle.runtime)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.json.test)
    for (variant in listOf("debug", "release")) {
        if (providers.gradleProperty("lody.${variant}RustSdk").isPresent || file("src/main/jniLibs").isDirectory) {
            add("${variant}Implementation", libs.rustls.verifier)
        }
    }
    androidTestImplementation(libs.test.core)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.runtime)
    implementation(libs.activity.compose)
    implementation(libs.compose.material3)
    implementation(libs.compose.foundation)
    implementation(libs.camerax.core)
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.camerax.view)
    implementation(libs.zxing.core)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
    implementation(libs.reorderable)
    // Chat transcript: QuickJS runs the shared remend repair; Markdown renders per block.
    implementation(libs.quickjs)
    testImplementation(libs.quickjs.jvm)
    implementation(libs.markdown.parser)
    implementation(libs.markdown.renderer.m3)
    implementation(libs.markdown.renderer.code)
    implementation(libs.androidsvg)
    implementation("${libs.jna.get().module}:${libs.jna.get().version}@aar")
    testImplementation(libs.jna)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.test.core)
    androidTestImplementation(libs.test.runner)
    androidTestImplementation(libs.test.junit)
}

abstract class RuntimeAssets : Exec() {
    @get:OutputDirectory abstract val mainAssets: DirectoryProperty
    @get:OutputDirectory abstract val debugAssets: DirectoryProperty
}
val generateRuntimeAssets = tasks.register<RuntimeAssets>("generateRuntimeAssets") {
    workingDir(rootProject.file("runtime"))
    inputs.property("mobileVersionName", mobileVersionName)
    environment("LODY_MOBILE_VERSION", mobileVersionName)
    commandLine(nodeExecutable, "build.mjs")
    inputs.dir(rootProject.file("runtime/vendor"))
    inputs.dir(rootProject.file("runtime/src"))
    inputs.file(rootProject.file("runtime/build.mjs"))
    inputs.property("backendStorageSuffix", backends["STORAGE_SUFFIX"].toString())
    inputs.property("streamsWebSocket", backends["LORO_STREAMS_WS_ENABLED"].toString())
    inputs.file(rootProject.file("../shared/markdown-repair/entry.js"))
    listOfNotNull(
        providers.environmentVariable("LODY_GENUI_ROOT").orNull?.let { File(it, "src") },
        rootProject.file("../../../packages/genui/src"),
        rootProject.file("../genui/src"),
    ).firstOrNull { it.isDirectory }?.let { inputs.dir(it) }
    inputs.file(rootProject.file("runtime/snapshot.mjs"))
    inputs.file(rootProject.file("runtime/package-lock.json"))
    mainAssets.set(layout.buildDirectory.dir("generated/runtime/main"))
    debugAssets.set(layout.buildDirectory.dir("generated/runtime/debug"))
}
androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(generateRuntimeAssets) { it.mainAssets }
    if (variant.buildType == "debug") {
        variant.sources.assets?.addGeneratedSourceDirectory(generateRuntimeAssets) { it.debugAssets }
    }
}

val inputEvents = layout.buildDirectory.file("generated/test/session-input-events.json")
val generateSessionInputEvents = tasks.register<Exec>("generateSessionInputEvents") {
    workingDir(rootProject.file("runtime"))
    commandLine(nodeExecutable, "--experimental-strip-types", "test/session-input-events.mjs", inputEvents.get().asFile.absolutePath)
    inputs.file(rootProject.file("runtime/test/session-input-events.mjs"))
    inputs.file(rootProject.file("runtime/vendor/cloud-runtime/src/protocol/lody-shared/session-input-vectors.json"))
    inputs.file(rootProject.file("runtime/vendor/cloud-runtime/src/protocol/lody-shared/session-input-delivery.ts"))
    inputs.file(rootProject.file("runtime/vendor/cloud-runtime/src/runtime/queue-operations.ts"))
    inputs.file(rootProject.file("runtime/vendor/cloud-runtime/src/runtime/queue-transfer.ts"))
    inputs.file(rootProject.file("runtime/vendor/cloud-runtime/src/runtime/loro-history.ts"))
    inputs.file(rootProject.file("runtime/package-lock.json"))
    outputs.file(inputEvents)
}

tasks.withType<Test>().configureEach {
    dependsOn(generateSessionInputEvents)
    inputs.file(inputEvents)
    systemProperty("runtime.inputEvents", inputEvents.get().asFile.absolutePath)
    // Unit tests run the shipped remend bundle in the JVM QuickJS engine.
    dependsOn(generateRuntimeAssets)
    val markdownRepair = layout.buildDirectory.file("generated/runtime/main/markdown/MarkdownRepair.js")
    inputs.file(markdownRepair)
    systemProperty("markdown.repair", markdownRepair.get().asFile.absolutePath)
    val genuiRender = layout.buildDirectory.file("generated/runtime/main/markdown/GenuiRender.js")
    inputs.file(genuiRender)
    systemProperty("genui.bundle", genuiRender.get().asFile.absolutePath)
    inputs.file(rootProject.file("runtime/contract/fixtures.json"))
    systemProperty("runtime.fixtures", rootProject.file("runtime/contract/fixtures.json").absolutePath)
}
