import java.util.Properties

plugins {
    alias(libs.plugins.androidApplication)
}

val localSigningProperties = Properties().apply {
    rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use(::load)
}

fun signingValue(property: String, environment: String): String? =
    providers.gradleProperty(property).orNull?.takeIf { it.isNotBlank() }
        ?: localSigningProperties.getProperty(property)?.takeIf { it.isNotBlank() }
        ?: providers.environmentVariable(environment).orNull?.takeIf { it.isNotBlank() }

android {
    namespace = "com.udnahc.immichgallery.androidapp"
    compileSdk {
        version = release(libs.versions.android.compileSdk.get().toInt()) {
            minorApiLevel = libs.versions.android.compileMinorSdk.get().toInt()
        }
    }

    defaultConfig {
        applicationId = "com.udnahc.immichgallery"
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        versionCode = 3
        versionName = "1.2.0"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    val releaseStore = signingValue("immichGallery.releaseStoreFile", "IMMICH_GALLERY_RELEASE_STORE_FILE")
    val storePass = signingValue("immichGallery.releaseStorePassword", "IMMICH_GALLERY_RELEASE_STORE_PASSWORD")
    val alias = signingValue("immichGallery.releaseKeyAlias", "IMMICH_GALLERY_RELEASE_KEY_ALIAS")
    val keyPass = signingValue("immichGallery.releaseKeyPassword", "IMMICH_GALLERY_RELEASE_KEY_PASSWORD")
    val releaseSigning = if (releaseStore != null && storePass != null && alias != null && keyPass != null) {
        signingConfigs.create("release") {
            storeFile = rootProject.file(releaseStore)
            storePassword = storePass
            keyAlias = alias
            keyPassword = keyPass
        }
    } else null

    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("debug")
            if (releaseSigning != null) signingConfig = releaseSigning
        }

        create("devRelease") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(projects.composeApp)
}

tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    dependsOn(":composeApp:verifyDistributionLoginDefaults")
}
