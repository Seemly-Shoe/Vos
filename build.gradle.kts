import java.util.Properties

plugins {
    id("com.android.application") version "9.5.3"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.20"
}

// 可选签名：在仓库根目录放 keystore.properties（不提交），内容：
//   storeFile=keystore.jks
//   storePassword=...
//   keyAlias=...
//   keyPassword=...
// 没有这个文件时 release 产物不签名。
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties()
if (keystorePropsFile.exists()) {
    keystorePropsFile.inputStream().use { keystoreProps.load(it) }
}

android {
    namespace = "com.vos.iosbar"
    compileSdkVersion("android-37.1")
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "com.vos.iosbar"
        minSdk = 34
        targetSdk = 37
        versionCode = 468
        versionName = "4.66"
    }

    signingConfigs {
        if (keystorePropsFile.exists()) {
            create("local") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile", "keystore.jks"))
                storePassword = keystoreProps.getProperty("storePassword", "")
                keyAlias = keystoreProps.getProperty("keyAlias", "")
                keyPassword = keystoreProps.getProperty("keyPassword", "")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (keystorePropsFile.exists()) {
                signingConfig = signingConfigs.getByName("local")
            }
        }
    }

    sourceSets["main"].apply {
        manifest.srcFile("AndroidManifest.xml")
        java.srcDir("src")
        kotlin.srcDir("kotlin")
        res.srcDir("res")
        assets.srcDir("assets")
        resources.srcDir("resources")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources.excludes += setOf("META-INF/LICENSE*", "META-INF/NOTICE*")
    }
}

dependencies {
    compileOnly(files("libs/libxposed-api-102.jar"))
    // 隐藏 API（CompositionSamplingListener）编译期桩，只进 classpath，不进 dex
    compileOnly(files("libs/hidden-api-stubs.jar"))
    implementation(files("libs/libxposed-service-102.jar", "libs/libxposed-interface-102.jar"))

    implementation("io.github.itoseo:coui:0.0.1-alpha24")
    implementation("io.github.itoseo:coui-icons:0.0.1-alpha24")
    implementation("androidx.activity:activity-compose:1.13.0")
}
