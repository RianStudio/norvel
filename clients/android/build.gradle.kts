plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.rianstudio.norvel.client"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    defaultConfig {
        applicationId = "app.rianstudio.norvel.client"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        minSdk = 28
        targetSdk = 36
        resValue("string", "account_origin", providers.gradleProperty("norvelAccountOrigin").orElse("").get())
        versionCode = 1
        versionName = "0.0.1"
    }
    sourceSets.getByName("main").kotlin.srcDir("../../android/shared-ui/src/main/kotlin")
    sourceSets.getByName("main").kotlin.srcDirs("../../android/account/src/main/kotlin", "../account-shared/src/main/kotlin")

    buildTypes {
        debug { applicationIdSuffix = ".debug" }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        resValues = true
    }
    packaging.resources.merges += "META-INF/io.netty.versions.properties"
    packaging.resources.excludes += "META-INF/INDEX.LIST"
    sourceSets.getByName("main").kotlin.srcDir("../jvm-shared/src/main/kotlin")
}

dependencies {
    implementation("org.bouncycastle:bcprov-jdk15to18:1.87")
    implementation(project(":rian-theme"))
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation(platform("androidx.compose:compose-bom:2026.11.01"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation("com.mikepenz:multiplatform-markdown-renderer:0.45.0")
    implementation("com.mikepenz:multiplatform-markdown-renderer-m3:0.45.0")
    implementation("com.google.code.gson:gson:2.15.0")
    implementation("io.netty:netty-codec-http:4.2.21.Final")
    implementation("io.netty:netty-handler:4.2.21.Final")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("junit:junit:4.13.2")
    testImplementation("junit:junit:4.13.2")
}
