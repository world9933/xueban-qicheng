plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

// Opt-in, separate Android sandbox for physical QA. Ordinary debug builds keep
// the existing .dev package and its on-phone data untouched.
val qaApplicationId = providers.gradleProperty("studypalQaApplication")
    .map { it == "true" }
    .getOrElse(false)

android {
    namespace = "com.example.studyrpg"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.example.studyrpg"
        minSdk = 24
        targetSdk = 36
        versionCode = 6
        versionName = "6.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        debug {
            applicationIdSuffix = if (qaApplicationId) ".qa" else ".dev"
            versionNameSuffix = if (qaApplicationId) "-qa" else "-dev"
            resValue("string", "app_name", if (qaApplicationId) "学伴·启程 测试版" else "学伴·启程 开发版")
        }
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        buildConfig = true
        resValues = true
    }
    sourceSets["main"].assets.srcDir(rootProject.file("shared"))
    sourceSets["test"].resources.srcDir(rootProject.file("shared"))
    sourceSets["test"].resources.srcDir(project.file("src/main/assets"))
    sourceSets["testDebug"].resources.srcDir(project.file("src/debug/assets"))
    sourceSets["androidTest"].assets.srcDir(project.file("schemas"))
}

ksp { arg("room.schemaLocation", "$projectDir/schemas") }

// Both variants export the same schema. Serialize exporters on a fresh checkout.
tasks.matching { it.name == "kspReleaseKotlin" }.configureEach { mustRunAfter("kspDebugKotlin") }


dependencies {
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    coreLibraryDesugaring(libs.desugar.jdk)
    androidTestImplementation(libs.androidx.room.testing)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.ui.test.junit4)
    debugImplementation(libs.androidx.ui.test.manifest)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    debugImplementation(libs.androidx.ui.tooling)
}
