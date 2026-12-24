plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.metro)
    id("android-module-dependencies")
    id("test-module-dependencies")
    id("compose-test-module-dependencies")
    id("jacoco-module-dependencies")
}

android {
    namespace = "app.aaps.plus.home"
}

dependencies {
    implementation(project(":core:data"))
    implementation(project(":core:interfaces"))
    implementation(project(":core:keys"))
    implementation(project(":core:objects"))
    implementation(project(":core:ui"))
    implementation(project(":ui"))

    testImplementation(project(":shared:tests"))
}

// `plus/home/shots` draws pictures of home with a test and passes its choices as shots.* properties.
val shots = providers.gradlePropertiesPrefixedBy("shots.").get()
if (shots.isNotEmpty()) tasks.withType<Test>().configureEach {
    systemProperties(shots)
    systemProperty("robolectric.pixelCopyRenderMode", "hardware")
    outputs.upToDateWhen { false }
}
