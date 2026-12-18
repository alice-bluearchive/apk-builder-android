plugins {
    id("com.android.application")
}

android {
    namespace = "com.apkbuilder.studio"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.apkbuilder.studio"
        minSdk = 24
        targetSdk = 36
        versionCode = 22
        versionName = "1.12"

        // 只做 arm64：内嵌的 JDK / Termux 用户态 / SDK 工具都是 aarch64 的 ELF
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    packaging {
        jniLibs {
            // 关键：nativeLibraryDir 里必须是解压出来的真实文件，否则既不能 exec，
            // 也不能被 exec 出来的 bash 当命令入口（软链指回来）
            useLegacyPackaging = true
            keepDebugSymbols += setOf("**/lib*.so")
        }
    }

    androidResources {
        /*
         * 资产里的 5 个 zip（JDK / Gradle / SDK / m2）本身已经是 deflate 过的，
         * 让 aapt2 再压一遍既慢又几乎不省空间；关掉之后还快一点：
         * 首装时 AssetManager 直接从 APK 里流式读，不用边解压边解压。
         */
        noCompress += listOf("zip")
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    // 纯 Java 的 XZ 解压（org.tukaani:xz 1.9，约 115 KB）：下载 Termux openjdk deb 后
    // 要在手机上解 data.tar.xz，Android 没有内置 xz；直接放 app/libs 里，不走 Maven 解析。
    implementation(files("libs/xz-1.9.jar"))
}

// 除 xz 解压库外不依赖任何第三方库：终端渲染、ANSI 解析、软键盘输入
// 全部用 framework API 自己写，构建链上除 AGP 外零依赖。
