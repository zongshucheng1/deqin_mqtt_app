plugins { id("com.android.library"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.deqin.inout.host"
    testNamespace = "com.deqin.inout.sessiontest"
    compileSdk = 34
    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
        testApplicationId = "com.deqin.inout.sessiontest"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_1_8; targetCompatibility = JavaVersion.VERSION_1_8 }
    kotlinOptions { jvmTarget = "1.8" }
    testOptions { unitTests.isReturnDefaultValues = true }
}
dependencies {
    implementation("com.google.code.gson:gson:2.11.0") { exclude(group = "com.google.errorprone", module = "error_prone_annotations") }
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.5.2")
}
