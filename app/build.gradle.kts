import java.util.Properties

plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

// The key for the APK in this repository is private. Without it, builds use your own Android debug key.
val signing = Properties().apply {
    rootProject.file("signing/signing.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    namespace = "app.chiptune.tracker"
    compileSdk = 35
    defaultConfig {
        applicationId = "app.chiptune.tracker"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
    }
    signingConfigs {
        if (!signing.isEmpty) create("sideload") {
            storeFile = rootProject.file("signing/" + signing.getProperty("storeFile"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("keyPassword")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            vcsInfo.include = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.findByName("sideload") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    testOptions { unitTests { isIncludeAndroidResources = true } }
    lint { abortOnError = true }
}

// The app carries the license texts of itself and of the parts it includes.
val legal = tasks.register<Copy>("legal") {
    from(rootProject.file("LICENSE"), rootProject.file("licenses"))
    into(layout.buildDirectory.dir("legal/licenses"))
}
android.sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("legal"))
tasks.named("preBuild") { dependsOn(legal) }

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
}
