plugins {
    alias(libs.plugins.android.library)
    id("android-module-dependencies")
    id("test-module-dependencies")
    id("jacoco-module-dependencies")
}

android {
    namespace = "app.aaps.pump.ypsopump"
}

dependencies {
    api(project(":pump:ypsopump:protocol"))
    implementation(project(":core:utils"))

    testImplementation(project(":shared:tests"))
    // The shared Bluetooth transport contract runs on Robolectric, a JUnit 4 runner.
    testImplementation(libs.org.robolectric)
    testRuntimeOnly(libs.org.junit.vintage.engine)
}
