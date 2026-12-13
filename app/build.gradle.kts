plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Lit une valeur depuis une variable d'environnement (CI) ou le fichier .env (local, non versionné).
fun envValue(name: String): String {
    System.getenv(name)?.takeIf { it.isNotBlank() }?.let { return it.trim() }
    val f = rootProject.file(".env")
    if (f.exists()) {
        f.readLines().map { it.trim() }
            .firstOrNull { it.startsWith("$name=") }
            ?.let { return it.substringAfter("=").trim().trim('"', '\'') }
    }
    return ""
}

fun bcString(v: String): String = "\"" + v.filter { it.isLetterOrDigit() || it in "-_.+/=" } + "\""

android {
    namespace = "com.calmbreakout"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.calmbreakout"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.1"
        buildConfigField("String", "BINANCE_API_KEY", bcString(envValue("BINANCE_API_KEY")))
        buildConfigField("String", "BINANCE_API_SECRET", bcString(envValue("BINANCE_API_SECRET")))
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Signé avec la clé debug pour rester installable directement.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
}
