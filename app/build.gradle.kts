import java.util.Properties
import java.io.FileInputStream

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

// Firebase 설정 파일(app/google-services.json)이 있을 때만 플러그인을 적용합니다.
// 파일 없이 빌드하면 푸시(FCM)만 꺼진 상태로 동작합니다.
if (file("google-services.json").exists()) {
    apply(plugin = "com.google.gms.google-services")
}

val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) {
        load(FileInputStream(keystorePropertiesFile))
    }
}

// 배포 빌드(-PrequireReleaseConfig=true)는 서명·푸시 설정이 빠진 채로 성공하면 안 됩니다.
if (providers.gradleProperty("requireReleaseConfig").orNull == "true") {
    val missing = listOf(keystorePropertiesFile, file("google-services.json")).filterNot { it.exists() }
    if (missing.isNotEmpty()) {
        throw GradleException("requireReleaseConfig: missing ${missing.joinToString { it.name }}")
    }
}

android {
    namespace = "kr.or.kcaa.gwangju.portal"
    compileSdk = 36

    defaultConfig {
        applicationId = "kr.or.kcaa.gwangju.portal"
        minSdk = 26
        targetSdk = 36
        // 버전 관리 정책:
        // - 1 단위: 메이저 업데이트 (2.0.0, 3.0.0, ...)
        // - 0.1 단위: 마이너 업데이트 (1.1.0, 1.2.0, ...)
        // - 0.0.1 단위: 버그 픽스, 안정성 패치 (1.1.1, 1.1.2, ...)
        versionCode = 32
        versionName = "1.12.5"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "PORTAL_BASE_URL", "\"https://gwangju-work-portal.pages.dev/\"")
    }

    signingConfigs {
        create("release") {
            if (keystorePropertiesFile.exists()) {
                val storeFilePath = keystoreProperties.getProperty("RELEASE_STORE_FILE")
                storeFile = rootProject.file(storeFilePath)
                storePassword = keystoreProperties.getProperty("RELEASE_STORE_PASSWORD")
                keyAlias = keystoreProperties.getProperty("RELEASE_KEY_ALIAS")
                keyPassword = keystoreProperties.getProperty("RELEASE_KEY_PASSWORD")
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
                enableV4Signing = true
            }
        }
    }

    applicationVariants.all {
        val variant = this
        outputs
            .map { it as com.android.build.gradle.internal.api.BaseVariantOutputImpl }
            .forEach { output ->
                val vName = variant.versionName
                val bType = variant.buildType.name
                output.outputFileName = if (bType == "release") {
                    "kcook_wss_v${vName}.apk"
                } else {
                    "kcook_wss_v${vName}_debug.apk"
                }
            }
    }

    buildTypes {
        debug {
            isDebuggable = true
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (keystorePropertiesFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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
        unitTests {
            // Robolectric 이 매니페스트·리소스(FileProvider 등)를 읽을 수 있게 합니다.
            isIncludeAndroidResources = true
        }
    }
    // 앱 문자열은 한국어(기본 values/)뿐입니다. 라이브러리(Material, Firebase, Play 서비스 등)가 가져오는
    // en 을 포함한 다른 언어 리소스는 AAB 에서 제외합니다. Google Play 는 AAB 의 언어 구성을 검증하며
    // bundles.upload 가 "languages are not supported for translation: en" (HTTP 400) 으로 거부했습니다.
    // (AGP 8.7 에는 androidResources.localeFilters 가 없어 resourceConfigurations 를 씁니다.)
    defaultConfig {
        resourceConfigurations += listOf("ko")
    }
    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
}

// Robolectric 은 Android 런타임 jar 를 테스트 도중 직접 내려받아 요청 제한(HTTP 429)에 걸릴 수 있습니다.
// Gradle 이 받아 캐시하고 Robolectric 은 그 폴더만 읽게 합니다.
val robolectricRuntime34: Configuration by configurations.creating { isTransitive = false }
val robolectricRuntime35: Configuration by configurations.creating { isTransitive = false }
val robolectricRuntimeDir = layout.buildDirectory.dir("robolectric-runtime")
val syncRobolectricRuntime by tasks.registering(Sync::class) {
    // 같은 모듈의 두 버전이라, 하나의 configuration 에 넣으면 최신 하나만 남습니다.
    from(robolectricRuntime34, robolectricRuntime35)
    into(robolectricRuntimeDir)
}
tasks.withType<Test>().configureEach {
    dependsOn(syncRobolectricRuntime)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", robolectricRuntimeDir.get().asFile.absolutePath)
}

dependencies {
    robolectricRuntime34(libs.robolectric.android34)
    robolectricRuntime35(libs.robolectric.android35)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.swiperefreshlayout)
    implementation(libs.androidx.webkit)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.activity.ktx)
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.messaging)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.espresso.contrib)
}
