plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "dev.offlineoffice.office"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        minSdk = 31
        consumerProguardFiles("consumer-rules.pro")
    }

    // Native libraries & assets LibreOfficeKit/Collabora Online (git-ignored di third_party/lok/)
    sourceSets["main"].jniLibs.srcDir(rootDir.resolve("third_party/lok/jniLibs"))
    sourceSets["main"].assets.srcDir(rootDir.resolve("third_party/lok/assets"))

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    java {
        toolchain {
            languageVersion.set(JavaLanguageVersion.of(25))
            vendor.set(JvmVendorSpec.JETBRAINS)
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit)
    testImplementation(libs.org.json)
}
