plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.mika.browser"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.mika.browser"
        minSdk = 28
        targetSdk = 35
        versionCode = 3
        versionName = "0.3.0-alpha"
        ndk { abiFilters += listOf("arm64-v8a") }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies { implementation("org.mozilla.geckoview:geckoview:162.0.20261214154921") }
val verifyInputs by tasks.registering {
    doLast {
        require(file("src/main/assets/ublock/manifest.json").isFile) { "Run: python tools/prepare_ublock.py" }
        require(file("src/main/jniLibs/arm64-v8a/libmika_core.so").isFile) { "Build the Rust core with cargo ndk (see README)." }
    }
}
tasks.named("preBuild") { dependsOn(verifyInputs) }
