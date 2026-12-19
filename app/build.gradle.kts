import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// 签名信息放在 keystore.properties（缺失时 release 仍能构建，只是产出未签名包）
val keystoreProps = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
val hasKeystore = keystoreProps.getProperty("storeFile") != null

android {
    namespace = "com.hermes.mobile"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "com.hermes.mobile"
        minSdk = 28
        // 固定 28：Android 10+ 禁止从 App 私有目录执行文件，proot 与 rootfs 里的可执行文件依赖该行为
        targetSdk = 28
        versionCode = 39
        versionName = "1.0.0"
    }

    flavorDimensions += "tier"
    productFlavors {
        create("lite") {
            dimension = "tier"
            // 三档包名互不相同，同一台设备可以并存，也避免覆盖安装时签名/数据互相顶掉
            applicationIdSuffix = ".lite"
            buildConfigField("String", "TIER_ID", "\"lite\"")
            buildConfigField("String", "TIER_LABEL", "\"Lite\"")
        }
        create("standard") {
            dimension = "tier"
            applicationIdSuffix = ".standard"
            buildConfigField("String", "TIER_ID", "\"standard\"")
            buildConfigField("String", "TIER_LABEL", "\"Standard\"")
        }
        create("pro") {
            dimension = "tier"
            applicationIdSuffix = ".pro"
            buildConfigField("String", "TIER_ID", "\"pro\"")
            buildConfigField("String", "TIER_LABEL", "\"Pro\"")
        }
    }

    signingConfigs {
        create("release") {
            if (hasKeystore) {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (hasKeystore) signingConfig = signingConfigs.getByName("release")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    // 只发 arm64-v8a：x86_64（模拟器 / 少数平板）不再支持，也不再产出 universal 包。
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a")
            isUniversalApk = false
        }
    }

    // 预装 rootfs 镜像本身已压缩，再压一遍既费时又拿不到长度
    androidResources {
        localeFilters += listOf("zh", "en")
        noCompress += listOf("img", "agent")
    }

    lint {
        // Termux 类应用必须把 targetSdk 压在 28：API 29+ 起 App 私有目录禁止执行文件，
        // proot 和 rootfs 里的 node 都跑不起来。Google Play 的 targetSdk 门槛对本项目不适用。
        disable += "ExpiredTargetSdkVersion"
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.11.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
