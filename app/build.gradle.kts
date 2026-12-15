import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    id("org.jetbrains.kotlin.plugin.compose")
}

val supportValues = Properties().apply {
    val file = rootProject.layout.projectDirectory.file("bayan-support.properties")
    providers.fileContents(file).asText.orNull?.let { load(it.reader()) }
}

val supportFields = listOf("BINANCE_ID", "PAYMENT_EMAIL", "BANK_BENEFICIARY", "BANK_IBAN",
    "BANK_SWIFT", "BENEFICIARY_BANK", "INTERMEDIARY_BANK")

fun supportLiteral(name: String): String {
    val value = supportValues.getProperty(name, "")
        .replace("\\", "\\\\").replace("\"", "\\\"")
        .replace("\r", "\\r").replace("\n", "\\n").replace("\t", "\\t")
    return "\"$value\""
}

android {
    namespace = "com.bayan.studio"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.bayan.studio"
        minSdk = 23
        vectorDrawables.useSupportLibrary = true
        targetSdk = 37
        versionCode = 1
        versionName = "1.0.0"

        supportFields.forEach { field ->
            buildConfigField("String", "SUPPORT_$field", supportLiteral(field))
        }

    }

    buildTypes {
        release {
            optimization {
                enable = true
            }
        }
        create("play") {
            initWith(getByName("release"))
            matchingFallbacks.add("release")
            supportFields.forEach { field -> buildConfigField("String", "SUPPORT_$field", "\"\"") }
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    constraints {
        implementation("com.google.guava:guava:33.7.2-android") {
            because("Includes the Android deserialization fix for CVE-2026-102554")
        }
    }
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.core.ktx)
    implementation("androidx.exifinterface:exifinterface:1.4.2")
    implementation(libs.material)
    val composeBom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(composeBom)
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("androidx.media3:media3-transformer:1.10.0")
    implementation("androidx.media3:media3-ui:1.10.0")
    implementation("androidx.media3:media3-effect:1.10.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
