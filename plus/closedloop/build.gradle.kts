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
    namespace = "app.aaps.plus.closedloop"
}

dependencies {
    implementation(project(":core:data"))
    implementation(project(":core:interfaces"))
    implementation(project(":core:keys"))
    implementation(project(":core:objects"))
    implementation(project(":core:ui"))
    implementation(project(":plugins:aps"))
    implementation(project(":plus:closedloop:core"))
    implementation(project(":plus:ui"))
    implementation(project(":ui"))

    testImplementation(project(":database:impl"))
    testImplementation(project(":database:persistence"))
    testImplementation(project(":shared:tests"))
}
