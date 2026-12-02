import java.util.Properties

plugins {
    id("com.android.application")
}

// Local signing secrets are read from local.properties (git-ignored).
val secrets = Properties()
val localProps = rootProject.file("local.properties")
if (localProps.exists()) localProps.inputStream().use { secrets.load(it) }

android {
    namespace = "com.rivalafk.klyd"
    compileSdk = 36

    defaultConfig {
        // "com.rival-afk.klyd" contains a hyphen, which is not a valid Android
        // package segment. The closest legal identifier is used instead.
        applicationId = "com.rivalafk.klyd"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "0.2.0"
    }

    signingConfigs {
        val ksPath = secrets.getProperty("klyd.keystore.file")
        if (ksPath != null) {
            create("release") {
                storeFile = rootProject.file(ksPath)
                storePassword = secrets.getProperty("klyd.keystore.password")
                keyAlias = secrets.getProperty("klyd.key.alias")
                keyPassword = secrets.getProperty("klyd.key.password")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (signingConfigs.findByName("release") != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("androidx.recyclerview:recyclerview:1.3.2")
}
