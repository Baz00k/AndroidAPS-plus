plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.compose.compiler)
    id("android-module-dependencies")
}

android {
    namespace = "app.aaps.plus.ui"
}

dependencies {
    implementation(project(":core:ui"))
}
