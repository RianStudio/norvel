import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.HexFormat

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

abstract class PrepareMandarinModel : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE)
    abstract val archive: RegularFileProperty
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE)
    abstract val runtimeAar: RegularFileProperty
    @get:OutputDirectory abstract val assets: DirectoryProperty

    private fun verifySha256(file: File, expected: String, label: String) {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            DigestInputStream(input, digest).use { it.transferTo(OutputStream.nullOutputStream()) }
        }
        val actual = HexFormat.of().formatHex(digest.digest())
        check(actual == expected) { "$label checksum mismatch: $actual != $expected" }
    }

    private fun pickUnique(files: List<File>, prefix: String): File {
        val exact = files.filter { it.isFile && it.name.startsWith(prefix) && it.name.endsWith(".onnx") }
        val int8 = exact.filter { it.name.endsWith(".int8.onnx") }
        val candidates = if (int8.isNotEmpty()) int8 else exact
        check(candidates.size == 1) { "Expected single $prefix model file, found ${candidates.map { it.name }}" }
        return candidates.single()
    }

    @TaskAction fun prepare() {
        verifySha256(
            runtimeAar.get().asFile,
            "7744a3a8f08f017d59c2d8ed8d9b700345561f5abe9f4e06dc6eaef3a0b977b4",
            "sherpa-onnx runtime AAR",
        )
        val source = archive.get().asFile
        verifySha256(
            source,
            "1a6a02447bc3e7904ff285e40446ca8f368a951f0c64ae435d389a3592faaea1",
            "Mandarin Zipformer model",
        )
        val rootDir = assets.get().asFile
        rootDir.deleteRecursively()
        val outDir = assets.dir("sherpa-mandarin").get().asFile.apply { mkdirs() }
        val tempDir = Files.createTempDirectory("sherpa-mandarin-unpack-").toFile()
        try {
            val status = ProcessBuilder("tar", "-xjf", source.absolutePath, "-C", tempDir.absolutePath)
                .inheritIO()
                .start()
                .waitFor()
            check(status == 0) { "tar extract failed with exit code $status" }
            val unpacked = tempDir.walkTopDown().filter { it.isFile }.toList()
            val mapping = mapOf(
                "encoder.onnx" to pickUnique(unpacked, "encoder"),
                "decoder.onnx" to pickUnique(unpacked, "decoder"),
                "joiner.onnx" to pickUnique(unpacked, "joiner"),
                "tokens.txt" to unpacked.single { it.name == "tokens.txt" },
            )
            mapping.forEach { (destName, srcFile) ->
                check(srcFile.length() > 0L) { "Empty model asset: ${srcFile.name}" }
                srcFile.copyTo(File(outDir, destName), overwrite = true)
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }
}

val mandarinModel = configurations.create("mandarinModel") {
    isCanBeConsumed = false
    isTransitive = false
}
val sherpaRuntime = configurations.create("sherpaRuntime") {
    isCanBeConsumed = false
    isTransitive = false
}
val prepareMandarinModel = tasks.register<PrepareMandarinModel>("prepareMandarinModel") {
    archive.set(layout.file(mandarinModel.elements.map { it.single().asFile }))
    runtimeAar.set(layout.file(sherpaRuntime.elements.map { it.single().asFile }))
}
androidComponents.onVariants(androidComponents.selector().all()) { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(prepareMandarinModel, PrepareMandarinModel::assets)
}

fun releaseConfigValue(propertyName: String, envName: String): String? =
    providers.gradleProperty(propertyName).orNull?.takeIf { it.isNotBlank() }
        ?: providers.environmentVariable(envName).orNull?.takeIf { it.isNotBlank() }

android {
    namespace = "app.rianstudio.norvel"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "app.rianstudio.norvel"
        minSdk = 28
        targetSdk = 36
        resValue("string", "account_origin", providers.gradleProperty("norvelAccountOrigin").orElse("").get())
        resValue("string", "norvel_fcm_app_id", providers.gradleProperty("norvelFcmAppId").orElse("").get())
        resValue("string", "norvel_fcm_api_key", providers.gradleProperty("norvelFcmApiKey").orElse("").get())
        resValue("string", "norvel_fcm_project_id", providers.gradleProperty("norvelFcmProjectId").orElse("").get())
        resValue("string", "norvel_fcm_sender_id", providers.gradleProperty("norvelFcmSenderId").orElse("").get())
        versionCode = 1
        versionName = "0.1.0"
        manifestPlaceholders["mailFixtureEnabled"] = providers.gradleProperty("norvelTestMail").orNull == "true"
        manifestPlaceholders["calendarFixtureEnabled"] = providers.gradleProperty("norvelTestCalendar").orNull == "true"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    sourceSets.getByName("main").kotlin.srcDirs(
        "../../shared-ui/src/main/kotlin",
        "../../account/src/main/kotlin",
        "../../../clients/account-shared/src/main/kotlin",
    )

    val releaseStorePath = releaseConfigValue("norvelReleaseStoreFile", "NORVEL_RELEASE_STORE_FILE")
    val releaseStorePassword = releaseConfigValue("norvelReleaseStorePassword", "NORVEL_RELEASE_STORE_PASSWORD")
    val releaseKeyAlias = releaseConfigValue("norvelReleaseKeyAlias", "NORVEL_RELEASE_KEY_ALIAS")
    val releaseKeyPassword = releaseConfigValue("norvelReleaseKeyPassword", "NORVEL_RELEASE_KEY_PASSWORD")
    val configuredReleaseSigning = if (
        releaseStorePath != null &&
        releaseStorePassword != null &&
        releaseKeyAlias != null &&
        releaseKeyPassword != null
    ) {
        val candidate = file(releaseStorePath)
        if (candidate.isFile) {
            signingConfigs.create("release") {
                storeFile = candidate
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        } else {
            null
        }
    } else {
        null
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            resValue("string", "app_name", "Norvel · Dev")
        }
        release {
            resValue("string", "app_name", "Norvel")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (configuredReleaseSigning != null) {
                signingConfig = configuredReleaseSigning
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        resValues = true
        buildConfig = true
    }

    sourceSets.getByName("debug").assets.srcDir("../../../clients/web/assets")

    packaging.resources.merges += "META-INF/io.netty.versions.properties"
    packaging.resources.excludes += "META-INF/INDEX.LIST"
}

ksp {
    arg("room.schemaLocation", layout.projectDirectory.dir("schemas").asFile.absolutePath)
}

dependencies {
    add(mandarinModel.name, "com.k2fsa.sherpa.models:sherpa-onnx-streaming-zipformer-multi-zh-hans-int8:2023-12-13@tar.bz2")
    add(sherpaRuntime.name, "com.k2fsa.sherpa:sherpa-onnx-static-link-onnxruntime:2.0.3@aar")
    val cameraX = "1.7.0"
    implementation("androidx.camera:camera-camera2:$cameraX")
    implementation("androidx.camera:camera-lifecycle:$cameraX")
    implementation("androidx.camera:camera-view:$cameraX")
    implementation("com.k2fsa.sherpa:sherpa-onnx-static-link-onnxruntime:2.0.3@aar")
    implementation("com.google.firebase:firebase-messaging:26.0.0")
    implementation("androidx.fragment:fragment:1.6.2")
    implementation("org.bouncycastle:bcprov-jdk15to18:1.87")
    implementation(project(":rian-theme"))
    implementation(platform("androidx.compose:compose-bom:2026.11.01"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation("com.mikepenz:multiplatform-markdown-renderer:0.45.0")
    implementation("com.mikepenz:multiplatform-markdown-renderer-m3:0.45.0")
    implementation("com.google.code.gson:gson:2.15.0")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    debugImplementation("com.google.zxing:core:3.5.4")
    debugImplementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("io.netty:netty-codec-http:4.2.21.Final")
    debugImplementation("io.netty:netty-handler:4.2.21.Final")
    testImplementation("junit:junit:4.13.2")
    implementation("androidx.room:room-runtime:2.8.5")
    implementation("androidx.sqlite:sqlite:2.7.1")
    implementation("net.zetetic:sqlcipher-android:4.20.0")
    ksp("androidx.room:room-compiler:2.8.5")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("junit:junit:4.13.2")
}
