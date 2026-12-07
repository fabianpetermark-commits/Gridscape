plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.roborazzi)
}

val gdxNatives by configurations.creating

android {
    namespace = "com.minigames.gridscape"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "com.minigames.gridscape"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 1
        versionName = "0.1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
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

    buildFeatures {
        compose = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.useJUnitPlatform()
            }
        }
    }

    sourceSets.getByName("main").jniLibs.srcDir(layout.buildDirectory.dir("generated/gdxJniLibs"))
}

roborazzi {
    outputDir.set(layout.buildDirectory.dir("outputs/roborazzi"))
}

val extractGdxNatives by tasks.registering {
    val nativeArchives = gdxNatives
    val outputDirectory = layout.buildDirectory.dir("generated/gdxJniLibs")
    inputs.files(nativeArchives)
    outputs.dir(outputDirectory)

    doLast {
        val abiByClassifier = mapOf(
            "natives-arm64-v8a" to "arm64-v8a",
            "natives-armeabi-v7a" to "armeabi-v7a",
            "natives-x86" to "x86",
            "natives-x86_64" to "x86_64",
        )
        val destinationRoot = outputDirectory.get().asFile
        nativeArchives.files.forEach { archive ->
            val abi = abiByClassifier.entries
                .firstOrNull { archive.name.contains(it.key) }
                ?.value
                ?: error("Unknown libGDX native archive: ${archive.name}")
            project.copy {
                from(project.zipTree(archive))
                include("*.so")
                into(destinationRoot.resolve(abi))
            }
        }
    }
}

tasks.named("preBuild").configure {
    dependsOn(extractGdxNatives)
}

dependencies {
    implementation(project(":core:models"))
    implementation(project(":core:engine"))
    implementation(project(":core:input"))
    implementation(project(":core:rendering"))
    implementation(project(":core:storage"))
    implementation(project(":games:grid-hunter"))

    // Isolated libGDX prototype host; Compose remains the production launcher.
    implementation("com.badlogicgames.gdx:gdx:1.13.1")
    implementation("com.badlogicgames.gdx:gdx-backend-android:1.13.1")
    gdxNatives("com.badlogicgames.gdx:gdx-platform:1.13.1:natives-arm64-v8a")
    gdxNatives("com.badlogicgames.gdx:gdx-platform:1.13.1:natives-armeabi-v7a")
    gdxNatives("com.badlogicgames.gdx:gdx-platform:1.13.1:natives-x86")
    gdxNatives("com.badlogicgames.gdx:gdx-platform:1.13.1:natives-x86_64")

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)

    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.junit4)
    testImplementation(libs.junit.vintage.engine)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)
    testRuntimeOnly(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    debugImplementation(libs.compose.ui.test.manifest)
}
