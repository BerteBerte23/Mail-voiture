import java.util.Properties

plugins { id("com.android.application") }

// Signature : fichier android/signing.properties, jamais publié sur GitHub.
val signature = Properties().apply {
    rootProject.file("signing.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    namespace = "app.mailvoiture"
    compileSdk = 37
    defaultConfig {
        applicationId = "app.mailvoiture"
        minSdk = 28
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    if (signature.isNotEmpty()) signingConfigs.create("perso") {
        storeFile = file(signature.getProperty("fichier"))
        storePassword = signature.getProperty("motDePasse")
        keyAlias = signature.getProperty("alias")
        keyPassword = signature.getProperty("motDePasse")
    }
    buildTypes.getByName("release") {
        isMinifyEnabled = false
        signingConfig = signingConfigs.findByName("perso")
    }
    testOptions.unitTests.isIncludeAndroidResources = true
}

dependencies {
    implementation("androidx.media3:media3-exoplayer:1.11.2")
    implementation("androidx.media3:media3-session:1.11.2")
    implementation("com.google.android.gms:play-services-auth:22.0.0")
    implementation("org.jsoup:jsoup:1.24.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test:core:1.7.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
