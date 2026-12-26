plugins {
    id("kmp-test-defaults")
    kotlin("multiplatform")
    id("kotlinx-serialization")
}

// Test-only harness module: pure jvm() KMP so :ios:shell:checkMigratedModules stays green without
// linking test tooling into the iOS app framework.
kotlin {
    jvm()

    sourceSets {
        commonMain {
            dependencies {
                implementation(project(":core:data"))
                implementation(project(":core:interfaces"))
                implementation(project(":core:objects"))
                implementation(project.dependencies.platform(libs.kotlinx.serialization.bom))
                implementation(libs.kotlinx.serialization.json)
                implementation(libs.kotlinx.datetime)
            }
        }
        getByName("commonTest") {
            dependencies {
                implementation(kotlin("test"))
            }
        }
        getByName("jvmTest") {
            dependencies {
                implementation(project(":plugins:aps"))
                implementation(libs.org.junit.jupiter)
                implementation(libs.com.google.truth)
                runtimeOnly(libs.org.junit.platform.launcher)
            }
        }
    }
}

val recordedFixturesDir = rootProject.file("app/src/androidTest/assets/results")
val jvmTestResDir = layout.projectDirectory.dir("src/jvmTest/res")

tasks.named<Test>("jvmTest") {
    inputs.dir(recordedFixturesDir)
        .withPropertyName("recordedApsResultFixtures")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(jvmTestResDir)
        .withPropertyName("simJvmTestResources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("aaps.sim.fixturesDir", recordedFixturesDir.absolutePath)
    systemProperty("aaps.sim.resDir", jvmTestResDir.asFile.absolutePath)
}
