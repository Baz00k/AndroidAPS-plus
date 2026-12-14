plugins {
    alias(libs.plugins.android.library)
    id("android-module-dependencies")
    id("test-module-dependencies")
    id("jacoco-module-dependencies")
}

android {
    namespace = "app.aaps.pump.ypsopump.protocol"
}

dependencies {
    api(project(":core:interfaces"))
    implementation(libs.com.google.crypto.tink)

    testImplementation(project(":shared:tests"))
}

val factsDocument = rootProject.file("docs/ypsopump-protocol.md")

tasks.withType<Test>().configureEach {
    inputs.file(factsDocument).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("factsDocument")
    systemProperty("ypso.factsDocument", factsDocument.absolutePath)
}
