import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val handLandmarkerModelUrl =
    "https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/1/hand_landmarker.task"
val handLandmarkerModelFile = layout.projectDirectory.file("src/main/assets/hand_landmarker.task")

val debugKeystorePath: String? = System.getenv("DEBUG_KEYSTORE_PATH")
val localDebugKeystore = file("debug.keystore")

android {
    namespace = "com.romit.handarhud"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.romit.handarhud"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"

        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        getByName("debug") {
            val envKeystore = debugKeystorePath?.let(::file)?.takeIf { it.exists() }
            val chosenKeystore = envKeystore ?: localDebugKeystore.takeIf { it.exists() }
            if (chosenKeystore != null) {
                storeFile = chosenKeystore
                storePassword = System.getenv("DEBUG_KEYSTORE_PASSWORD") ?: "android"
                keyAlias = System.getenv("DEBUG_KEY_ALIAS") ?: "androiddebugkey"
                keyPassword = System.getenv("DEBUG_KEY_PASSWORD") ?: "android"
            }
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("debug")
        }
        getByName("release") {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        viewBinding = false
        buildConfig = true
    }

    androidResources {
        noCompress += "task"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

val downloadHandLandmarkerModel by tasks.registering {
    group = "mediapipe"
    description = "Downloads the float16 MediaPipe hand_landmarker.task model into app/src/main/assets."
    outputs.file(handLandmarkerModelFile)

    doLast {
        val target = handLandmarkerModelFile.asFile
        if (target.exists() && target.length() > 1_000_000L) {
            logger.lifecycle("Model already present: ${target.absolutePath} (${target.length()} bytes)")
            return@doLast
        }
        target.parentFile.mkdirs()
        logger.lifecycle("Downloading MediaPipe model from $handLandmarkerModelUrl ...")
        val tempFile = file("${target.absolutePath}.tmp")
        URI(handLandmarkerModelUrl).toURL().openStream().use { input ->
            tempFile.outputStream().use { output ->
                input.copyTo(output)
            }
        }
        if (tempFile.length() < 1_000_000L) {
            tempFile.delete()
            throw GradleException("Downloaded hand_landmarker.task appears invalid or truncated.")
        }
        if (!tempFile.renameTo(target)) {
            tempFile.copyTo(target, overwrite = true)
            tempFile.delete()
        }
        logger.lifecycle("Saved model: ${target.absolutePath} (${target.length()} bytes)")
    }
}

val verifyHandLandmarkerModel by tasks.registering {
    group = "mediapipe"
    description = "Fails the build clearly if app/src/main/assets/hand_landmarker.task is missing or invalid."
    inputs.files(fileTree("src/main/assets") { include("hand_landmarker.task") })

    doLast {
        val model = handLandmarkerModelFile.asFile
        if (!model.exists() || model.length() < 1_000_000L) {
            throw GradleException(
                """
                Missing or invalid MediaPipe model file: ${model.absolutePath}
                Download it before building with:
                  ./gradlew :app:downloadHandLandmarkerModel
                Or manually from:
                  $handLandmarkerModelUrl
                """.trimIndent()
            )
        }
        logger.lifecycle("Verified hand_landmarker.task (${model.length()} bytes)")
    }
}

tasks.named("preBuild") {
    dependsOn(verifyHandLandmarkerModel)
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("com.google.android.material:material:1.12.0")

    val cameraxVersion = "1.4.0"
    implementation("androidx.camera:camera-core:$cameraxVersion")
    implementation("androidx.camera:camera-camera2:$cameraxVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraxVersion")
    implementation("androidx.camera:camera-view:$cameraxVersion")

    implementation("com.google.mediapipe:tasks-vision:0.10.21")
}
