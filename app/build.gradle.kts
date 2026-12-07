import java.net.URI
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.ZipInputStream

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// ---------------------------------------------------------------------------------------------
// On-device models: BirdNET+ V3.0 Global 10K (mobile build), Apache-2.0, by the BirdNET team.
// The ~70 MB package is downloaded once at build time (checksum-verified) and bundled into the
// APK, so the installed app never needs the internet.
// ---------------------------------------------------------------------------------------------
abstract class FetchModelTask : DefaultTask() {
    @get:Input abstract val url: Property<String>
    @get:Input abstract val sha256: Property<String>
    @get:Internal abstract val cacheFile: RegularFileProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    private fun sha(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    @TaskAction
    fun run() {
        val zip = cacheFile.get().asFile
        if (!zip.exists() || sha(zip) != sha256.get()) {
            zip.parentFile.mkdirs()
            logger.lifecycle("Downloading species models (~70 MB) from Zenodo…")
            val tmp = File(zip.path + ".part")
            URI(url.get()).toURL().openStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
            val got = sha(tmp)
            check(got == sha256.get()) { "Model download checksum mismatch: $got" }
            tmp.renameTo(zip)
        }
        val out = outputDir.get().asFile.resolve("model")
        out.deleteRecursively()
        out.mkdirs()
        val wanted = mapOf(
            "BirdNET+_V3.0_Global_10K_FP16_BNL.onnx" to "audio.onnx",
            "BirdNET+_Geomodel_V3.0.5_Global_10K_FP16_BNL.onnx" to "geo.onnx",
            "BirdNET+_V3.0_Global_10K_Labels.csv" to "labels.csv",
            "MODEL_LICENSE.txt" to "MODEL_LICENSE.txt",
            "ACCEPTABLE_USE.txt" to "ACCEPTABLE_USE.txt",
        )
        ZipInputStream(zip.inputStream().buffered()).use { zin ->
            while (true) {
                val e = zin.nextEntry ?: break
                val target = wanted[e.name.substringAfterLast('/')] ?: continue
                out.resolve(target).outputStream().use { zin.copyTo(it) }
            }
        }
        check(wanted.values.all { out.resolve(it).exists() }) { "Model package is missing files" }
    }
}

val fetchModel = tasks.register<FetchModelTask>("fetchModel") {
    url.set("https://zenodo.org/api/records/24362980/files/BirdNET+_V3.0_Global_10K_BNL.zip/content")
    sha256.set("240911847d73d9ed36697779077f4520f6c69e9a37869f3771b5f5cfa342c560")
    cacheFile.set(rootProject.layout.projectDirectory.file(".model-cache/BirdNET+_V3.0_Global_10K_BNL.zip"))
    outputDir.set(layout.buildDirectory.dir("generated/modelAssets"))
}

val mapsApiKey: String = (
    providers.gradleProperty("MAPS_API_KEY").orNull?.trim()?.takeIf { it.isNotEmpty() }
        ?: System.getenv("MAPS_API_KEY")?.trim()?.takeIf { it.isNotEmpty() }
        ?: rootProject.file("local.properties")
            .takeIf { it.exists() }
            ?.let { propsFile ->
                Properties().apply {
                    propsFile.inputStream().use { load(it) }
                }.let { props ->
                    props.getProperty("MAPS_API_KEY")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: props.getProperty("maps.apiKey")?.trim()?.takeIf { it.isNotEmpty() }
                }
            }
        ?: ""
)

android {
    namespace = "io.github.alazcelik.birdcall"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.alazcelik.birdcall"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "2.0.0"

        manifestPlaceholders["MAPS_API_KEY"] = mapsApiKey
        buildConfigField("boolean", "HAS_MAPS_API_KEY", mapsApiKey.isNotBlank().toString())
    }

    signingConfigs {
        // Release signing from environment variables when available (CI / your own key),
        // otherwise the debug key so the release APK can still be side-loaded for testing.
        create("release") {
            val ks = System.getenv("RELEASE_KEYSTORE")
            if (ks != null && file(ks).exists()) {
                storeFile = file(ks)
                storePassword = System.getenv("RELEASE_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("RELEASE_KEY_ALIAS")
                keyPassword = System.getenv("RELEASE_KEY_PASSWORD")
            } else {
                initWith(getByName("debug"))
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = true
        }
    }

    androidResources {
        noCompress += listOf("onnx")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(fetchModel, FetchModelTask::outputDir)
    }
}

tasks.withType<Test>().configureEach {
    dependsOn(fetchModel)
    systemProperty("modelDir", layout.buildDirectory.dir("generated/modelAssets/model").get().asFile.path)
    systemProperty("assetsDir", layout.projectDirectory.dir("src/main/assets").asFile.path)
    System.getProperty("samplesDir")?.let { systemProperty("samplesDir", it) }
    // Screen renders (Robolectric + Roborazzi) run only when asked for: -Drender.out=/dir
    val renderOut = System.getProperty("render.out")
    if (renderOut == null) exclude("**/render/**") else {
        systemProperty("render.out", renderOut)
        systemProperty("roborazzi.test.record", "true")
        maxHeapSize = "4g"
        // Optional: a folder holding Robolectric's android-all jar, for offline or rate-limited machines.
        System.getProperty("robolectric.dependency.dir")?.let {
            systemProperty("robolectric.offline", "true")
            systemProperty("robolectric.dependency.dir", it)
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.core:core-splashscreen:1.2.0")
    implementation("androidx.activity:activity-compose:1.12.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-service:2.10.0")
    implementation("androidx.navigation:navigation-compose:2.9.6")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")

    implementation("com.google.maps.android:maps-compose:7.0.0")
    implementation("com.google.android.gms:play-services-maps:20.1.0")
    implementation("com.google.android.gms:play-services-base:18.11.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.81.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.81.0")
    testImplementation(composeBom)
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.test:core:1.7.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("com.microsoft.onnxruntime:onnxruntime:1.32.0")
}
