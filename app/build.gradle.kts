plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}
val useFirebaseEmulators = providers.gradleProperty("lumenFirebaseEmulators").orNull == "true"
if (!useFirebaseEmulators && file("google-services.json").isFile) {
    apply(plugin = "com.google.gms.google-services")
}
android {
    namespace = "cl.inacap.lumen"
    compileSdk { version = release(37) }
    defaultConfig {
        applicationId = "com.inacap.lumen"
        if (useFirebaseEmulators) applicationIdSuffix = ".demo"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
        buildConfigField("boolean", "USE_FIREBASE_EMULATORS", useFirebaseEmulators.toString())
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.02.01"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.0")
    implementation(platform("com.google.firebase:firebase-bom:35.2.0"))
    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-firestore")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
