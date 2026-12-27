plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}
dependencyLocking { lockAllConfigurations() }
android {
    namespace = "id.my.hopenoodles.hopepos"
    compileSdk = 35
    defaultConfig {
        applicationId = "id.my.hopenoodles.hopepos"
        minSdk = 30
        targetSdk = 35
        versionCode = 7
        versionName = "2.0.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "POS_BASE_URL", "\"https://hopenoodles.my.id\"")
    }
    buildTypes {
        debug {
            val staging = providers.gradleProperty("hopePosStagingUrl").orNull
            if (staging != null) {
                require(staging.matches(Regex("https://[A-Za-z0-9.-]+(?::[0-9]+)?(?:/[A-Za-z0-9_/-]+)?/?")))
                buildConfigField("String", "POS_BASE_URL", "\"${staging.trimEnd('/')}\"")
            }
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    sourceSets.named("main") {
        kotlin.srcDir("src/main/kotlin")
        val bridge = "../../hope-pos-print-bridge/app/src/main/java/id/my/hopenoodles/hopepos"
        kotlin.srcDir("$bridge/bluetooth")
        kotlin.srcDir("$bridge/data/model")
    }
    sourceSets.named("androidTest") {
        assets.srcDir("schemas")
    }
}
ksp {
    arg("room.schemaLocation", layout.projectDirectory.dir("schemas").asFile.path)
}
dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.activity.compose)
    implementation(libs.compose.material)
    implementation(libs.lifecycle.compose)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.work)
    implementation(libs.okhttp)
    implementation(libs.coil)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
}
