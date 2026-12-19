plugins {
    id("com.android.application")
}

android {
    namespace = "com.opennotes.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.opennotes.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = false
    }
}

dependencies {
    implementation("androidx.activity:activity-ktx:1.13.0")
    implementation("androidx.core:core-ktx:1.19.1")

    // AndroidX Ink is the editable, pressure-aware input/rendering pipeline.
    implementation("androidx.ink:ink-authoring:1.1.0-alpha14")
    implementation("androidx.ink:ink-authoring-android:1.1.0-alpha14")
    implementation("androidx.ink:ink-brush:1.1.0-alpha14")
    implementation("androidx.ink:ink-geometry:1.1.0-alpha14")
    implementation("androidx.ink:ink-nativeloader:1.1.0-alpha14")
    implementation("androidx.ink:ink-strokes:1.1.0-alpha14")
    implementation("androidx.ink:ink-rendering:1.1.0-alpha14")
    implementation("androidx.ink:ink-storage:1.1.0-alpha14")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}
