import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.openmemo.glasses"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.openmemo.glasses"
        minSdk = 26
        targetSdk = 34
        versionCode = 2
        versionName = "0.1.1"
        ndk { abiFilters += "arm64-v8a" }
    }

    // Plugins are folders with plugin.properties (class=<object implementing OpenMemoPlugin>), java/,
    // and optional res/, AndroidManifest.xml, test/java/. See docs/PLUGINS.md.
    //  - plugins/        committed, part of every build (Maps, Spotify)
    //  - local-plugins/  git-ignored, only in the "personal" build (e.g. Smart Guitar)
    val sharedPlugins = pluginDirs(rootProject.file("plugins"))
    val localPlugins = pluginDirs(rootProject.file("local-plugins"))
    flavorDimensions += "edition"
    productFlavors {
        create("standard") { dimension = "edition"; isDefault = true }
        if (localPlugins.isNotEmpty()) create("personal") { dimension = "edition" }
    }
    sourceSets.getByName("main") {
        sharedPlugins.forEach { java.srcDir(it.resolve("java")); res.srcDir(it.resolve("res")) }
    }
    sourceSets.getByName("test") { sharedPlugins.forEach { java.srcDir(it.resolve("test/java")) } }
    sourceSets.getByName("standard") {
        java.srcDir(writePluginRegistry("standard", sharedPlugins))
        manifest.srcFile(writePluginManifest("standard", sharedPlugins))
    }
    if (localPlugins.isNotEmpty()) {
        sourceSets.getByName("personal") {
            localPlugins.forEach { java.srcDir(it.resolve("java")); res.srcDir(it.resolve("res")) }
            java.srcDir(writePluginRegistry("personal", sharedPlugins + localPlugins))
            manifest.srcFile(writePluginManifest("personal", sharedPlugins + localPlugins))
        }
        sourceSets.getByName("testPersonal") { localPlugins.forEach { java.srcDir(it.resolve("test/java")) } }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    ndkVersion = "27.2.12479018"
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        // localagents-rag ships RAG pieces we don't use; keep only the Gemma embedding model.
        jniLibs.excludes += listOf("**/libsqlite_vector_store_jni.so", "**/libtext_chunker_jni.so", "**/libgecko_embedding_model_jni.so")
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")

    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    // EmbeddingGemma on the phone, for understanding spoken commands (model files are imported by the user).
    implementation("com.google.ai.edge.localagents:localagents-rag:0.3.0")
    implementation("com.google.protobuf:protobuf-javalite:4.31.1") // used by localagents-rag but not declared

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

// --- Plugin folders -> generated registry + merged manifest -----------------------------------------

fun pluginDirs(root: File): List<File> =
    root.listFiles { f -> f.resolve("plugin.properties").exists() }.orEmpty().sortedBy { it.name }

fun pluginClass(dir: File): String {
    val props = Properties()
    dir.resolve("plugin.properties").inputStream().use { props.load(it) }
    return requireNotNull(props.getProperty("class")) { "${dir.name}/plugin.properties needs class=..." }
}

/** Generates `object Plugins { val all = listOf(...) }` for one flavor. Returns the source dir. */
fun writePluginRegistry(flavor: String, dirs: List<File>): File {
    val out = layout.buildDirectory.dir("generated/openmemoPlugins/$flavor/java").get().asFile
    val file = out.resolve("com/openmemo/glasses/plugins/Plugins.kt")
    file.parentFile.mkdirs()
    val entries = dirs.joinToString(",\n        ") { pluginClass(it) }
    file.writeText(
        "// Generated from plugins/ and local-plugins/ by app/build.gradle.kts. Do not edit.\n" +
            "package com.openmemo.glasses.plugins\n\n" +
            "object Plugins {\n    val all: List<OpenMemoPlugin> = listOf(\n        $entries\n    )\n}\n"
    )
    return out
}

/** Merges plugin manifests (permissions + <application> children) into one flavor manifest. */
fun writePluginManifest(flavor: String, dirs: List<File>): File {
    val manifests = dirs.map { it.resolve("AndroidManifest.xml") }.filter { it.exists() }.map { it.readText() }
    val permissions = manifests.flatMap { Regex("<uses-permission[^>]*/>").findAll(it).map { m -> m.value }.toList() }
    val components = manifests.mapNotNull { Regex("<application[^>]*>(.*)</application>", RegexOption.DOT_MATCHES_ALL).find(it)?.groupValues?.get(1) }
    val file = layout.buildDirectory.file("generated/openmemoPlugins/$flavor/AndroidManifest.xml").get().asFile
    file.parentFile.mkdirs()
    file.writeText(
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
            "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">\n" +
            permissions.joinToString("\n") { "    $it" } + "\n    <application>" + components.joinToString("\n") + "\n    </application>\n</manifest>\n"
    )
    return file
}
