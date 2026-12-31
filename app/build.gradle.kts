import java.io.File
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) {
        keystorePropsFile.inputStream().use { load(it) }
    }
}

// Release 签名来自 keystore.properties 或环境变量；任意一项非空就必须配齐，禁止静默回落 debug。
fun releaseSigningValue(propKey: String, envKey: String): String? =
    keystoreProps.getProperty(propKey)?.trim()?.takeIf { it.isNotEmpty() }
        ?: System.getenv(envKey)?.trim()?.takeIf { it.isNotEmpty() }

val releaseStorePath = releaseSigningValue("storeFile", "PHONE_PULSE_KEYSTORE")
val releaseStorePassword = releaseSigningValue("storePassword", "PHONE_PULSE_STORE_PASSWORD")
val releaseKeyAlias = releaseSigningValue("keyAlias", "PHONE_PULSE_KEY_ALIAS")
val releaseKeyPassword = releaseSigningValue("keyPassword", "PHONE_PULSE_KEY_PASSWORD")

val releaseSigningRequested = listOf(
    releaseStorePath,
    releaseStorePassword,
    releaseKeyAlias,
    releaseKeyPassword
).any { it != null }

val releaseStoreFile: File? = if (releaseSigningRequested) {
    val missing = mutableListOf<String>()
    if (releaseStorePath == null) missing += "storeFile (PHONE_PULSE_KEYSTORE)"
    if (releaseStorePassword == null) missing += "storePassword (PHONE_PULSE_STORE_PASSWORD)"
    if (releaseKeyAlias == null) missing += "keyAlias (PHONE_PULSE_KEY_ALIAS)"
    if (missing.isNotEmpty()) {
        error(
            "Release 签名配置不完整，缺少: ${missing.joinToString()}。" +
                "请补齐 keystore.properties 或环境变量 PHONE_PULSE_KEYSTORE / PHONE_PULSE_STORE_PASSWORD / " +
                "PHONE_PULSE_KEY_ALIAS / PHONE_PULSE_KEY_PASSWORD（keyPassword 缺省回退 storePassword）。"
        )
    }
    val resolved = rootProject.file(releaseStorePath!!)
    if (!resolved.exists()) {
        error("Release keystore not found: ${resolved.absolutePath}")
    }
    resolved
} else {
    null
}

android {
    namespace = "miyakko.phonepulse"
    compileSdk = 36

    defaultConfig {
        applicationId = "miyakko.phonepulse"
        minSdk = 26
        targetSdk = 35
        versionCode = 4
        versionName = "0.3.1"
    }

    signingConfigs {
        create("release") {
            if (releaseStoreFile != null) {
                storeFile = releaseStoreFile
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword ?: releaseStorePassword
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // 仅当完全没配置签名（本地/CI 无 secrets）才回退 debug；配置了就绝不静默回落
            signingConfig = if (releaseSigningRequested) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources.excludes += setOf(
            "/META-INF/{AL2.0,LGPL2.1}",
            "/META-INF/DEPENDENCIES",
            "/META-INF/*.kotlin_module",
            "DebugProbesKt.bin"
        )
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("androidx.health.connect:connect-client:1.1.0")

    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
