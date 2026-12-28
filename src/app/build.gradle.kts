import java.util.Properties
import groovy.json.JsonSlurper

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

val localSettings = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.isFile) file.inputStream().use { load(it) }
}
val localApplicationId = localSettings.getProperty("watchchat.applicationId")?.takeIf { it.isNotBlank() }
val releaseIdentity = JsonSlurper().parse(rootProject.file("release_identity.json")) as Map<*, *>

layout.buildDirectory.set(rootProject.layout.buildDirectory.dir("app"))
val legalAssets = tasks.register<Sync>("generateLegalAssets") {
    from(rootProject.file("../LICENSE"), rootProject.file("../AUTHORS.md"), rootProject.file("../docs/THIRD_PARTY_NOTICES.md"))
    into(layout.buildDirectory.dir("generated/legalAssets"))
}

android {
    namespace = "org.watchchat.app"
    compileSdk = 35
    defaultConfig {
        applicationId = localApplicationId ?: "org.watchchat.app"
        minSdk = 30
        targetSdk = 34
        versionCode = 62
        versionName = "0.14.2"
        buildConfigField("String", "APK_SIGNER_SHA256", "\"${releaseIdentity["apkSignerSha256"]}\"")
        buildConfigField("String", "WATCHCHAT_AUTHOR", "\"${releaseIdentity["author"]}\"")
        buildConfigField("String", "WATCHCHAT_REPOSITORY", "\"https://github.com/${releaseIdentity["repository"]}\"")
        buildConfigField("String", "WATCHCHAT_LICENSE", "\"${releaseIdentity["license"]}\"")
    }
    buildFeatures { buildConfig = true }
    sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.dir("generated/legalAssets"))
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (localApplicationId != null && localSettings.getProperty("watchchat.signWithDebugKey") == "true") {
                signingConfig = signingConfigs.getByName("debug")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.systemProperty("robolectric.dependency.repo.url", if (providers.gradleProperty("useRepositoryMirror").orNull == "true") "https://maven.aliyun.com/repository/central" else "https://repo.maven.apache.org/maven2")
        }
    }
}

tasks.named("preBuild") { dependsOn(legalAssets) }

dependencies {
    implementation("androidx.core:core:1.13.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
