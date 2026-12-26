import java.net.URI

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

fun buildStringLiteral(value: String) = "\"" +
    value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\r", "\r").replace("\n", "\n") + "\""

// Account-enabled builds must have a usable HTTPS endpoint at build time.
val accountApiAddress = providers.gradleProperty("JUSTIN_ACCOUNT_API").orNull.orEmpty()
val requireAccount = providers.gradleProperty("JUSTIN_REQUIRE_ACCOUNT").orNull == "true"
tasks.matching { it.name == "preDebugBuild" || it.name == "preReleaseBuild" }.configureEach {
    doFirst {
        if (requireAccount || accountApiAddress.isNotBlank()) {
            val endpoint = runCatching { URI(accountApiAddress) }.getOrNull()
            if (endpoint == null || endpoint.scheme != "https" || endpoint.host.isNullOrBlank() ||
                endpoint.rawUserInfo != null || endpoint.rawQuery != null || endpoint.rawFragment != null ||
                endpoint.rawPath.orEmpty() !in setOf("", "/") ||
                endpoint.host.lowercase() in setOf("localhost", "127.0.0.1", "::1", "[::1]") ||
                endpoint.port !in -1..65535 || endpoint.port == 0) {
                throw GradleException("Set JUSTIN_ACCOUNT_API to the public HTTPS API base URL before building account login.")
            }
        }
    }
}

android {
    namespace = "com.example"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.aistudio.vpn.vpxyzt"
        minSdk = 26
        targetSdk = 36
        versionCode = providers.gradleProperty("JUSTIN_RELEASE_VERSION_CODE").orNull?.toIntOrNull() ?: 13
        versionName = providers.gradleProperty("JUSTIN_RELEASE_VERSION_NAME").orNull ?: "1.0.12"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        for (key in listOf("JUSTIN_ACCOUNT_API", "JUSTIN_CATALOG_SIGNER", "JUSTIN_BOT_URL")) {
            buildConfigField("String", key, buildStringLiteral(providers.gradleProperty(key).orNull.orEmpty()))
        }
    }

    buildTypes {
        debug {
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
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    kotlin {
        jvmToolchain(21)
    }
    buildFeatures {
        buildConfig = true
        compose = true
    }
}

// A public APK must use account provisioning; never bundle a shared subscription.
tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    doFirst {
        if (!requireAccount || accountApiAddress.isBlank() ||
            providers.gradleProperty("JUSTIN_PUBLIC_RELEASE").orNull != "true" ||
            providers.gradleProperty("JUSTIN_RELEASE_VERSION_CODE").orNull != "13" ||
            providers.gradleProperty("JUSTIN_RELEASE_VERSION_NAME").orNull != "1.0.12") {
            throw GradleException("Configure your own endpoints locally as documented in docs/BUILD.md; use version 1.0.12 (13).")
        }
        val botUrl = providers.gradleProperty("JUSTIN_BOT_URL").orNull.orEmpty()
        if (!Regex("https://t\\.me/[A-Za-z][A-Za-z0-9_]{4,31}").matches(botUrl)) {
            throw GradleException("Set JUSTIN_BOT_URL to the public Telegram bot URL.")
        }
        if (!System.getenv("JUSTINVPN_SUB_URL").isNullOrBlank() ||
            !providers.gradleProperty("JUSTINVPN_SUB_URL").orNull.isNullOrBlank()) {
            throw GradleException("A public release must not contain a shared subscription URL.")
        }
    }
}

// Test-only, explicitly generated synthetic contract. No production endpoint is used.
val syntheticCdnContract = providers.gradleProperty("JUSTIN_CDN_TEST_CONTRACT").orNull
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    if (syntheticCdnContract != null) {
        inputs.file(syntheticCdnContract)
        systemProperty("justin.cdn.contract", syntheticCdnContract)
    }
}

dependencies {
    testImplementation("org.json:json:20260814")
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.coil.compose)
    implementation(libs.okhttp)
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")

    implementation(files("libs/libv2ray.aar"))

    debugImplementation(libs.androidx.ui.tooling)
    implementation("com.nimbusds:nimbus-jose-jwt:10.10")

    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
