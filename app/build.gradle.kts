plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 鲸鱼娘立绘是第三方素材，不随仓库分发。没放真图时用透明占位图，保证能编译。
val placeholderRes = layout.buildDirectory.dir("generated/placeholderRes").get().asFile
placeholderRes.deleteRecursively()
for (name in listOf("whale_cutout", "whale_selfie")) {
    val present = file("src/main/res").walkTopDown().any { it.isFile && it.nameWithoutExtension == name }
    if (!present) {
        val f = File(placeholderRes, "drawable/$name.xml")
        f.parentFile.mkdirs()
        f.writeText("<shape xmlns:android=\"http://schemas.android.com/apk/res/android\"><solid android:color=\"#00000000\"/></shape>\n")
    }
}

android {
    sourceSets.getByName("main").res.srcDir(placeholderRes)

    namespace = "com.dshpet.android"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.dshpet.android"
        minSdk = 28
        targetSdk = 34
        versionCode = 14
        versionName = "1.9.1"
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = false
            // 用 debug 签名，保证任何机器上都能直接安装
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    androidResources {
        // 动画 WebP 已经压过，构建时不要再二次处理
        noCompress += listOf("webp")
    }
}

dependencies {
    // 刻意零第三方依赖：只用 Android 框架 API（minSdk 28 足够）
    // 以下只在本地/CI 跑单元测试时使用，不会打进 APK
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.13")
}
