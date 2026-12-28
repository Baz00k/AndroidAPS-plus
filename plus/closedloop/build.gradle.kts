plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.metro)
    id("kotlinx-serialization")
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
    implementation(project(":database:impl"))
    implementation(project(":plugins:aps"))
    implementation(project(":plus:closedloop:core"))
    implementation(project(":plus:ui"))
    implementation(project(":ui"))
    implementation(libs.androidx.sqlite.bundled)
    implementation(project.dependencies.platform(libs.kotlinx.serialization.bom))
    implementation(libs.kotlinx.serialization.json)

    testImplementation(project(":database:persistence"))
    testImplementation(project(":plus:closedloop:sim"))
    testImplementation(project(":shared:tests"))
}

configurations.matching { it.name.endsWith("UnitTestRuntimeClasspath") }.configureEach {
    resolutionStrategy.dependencySubstitution {
        substitute(module("androidx.sqlite:sqlite-bundled-android"))
            .using(module("androidx.sqlite:sqlite-bundled-jvm:${libs.androidx.sqlite.bundled.get().version}"))
            .because("Host JVM unit tests require the JVM native SQLite library rather than the Android AAR variant")
    }
}
