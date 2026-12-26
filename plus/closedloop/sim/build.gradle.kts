plugins {
    id("kmp-test-defaults")
    kotlin("multiplatform")
    id("kotlinx-serialization")
}

kotlin {
    jvm()
    iosArm64()
    iosSimulatorArm64()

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

tasks.named<Test>("jvmTest") {
    inputs.dir(rootProject.file("app/src/androidTest/assets/results"))
        .withPropertyName("recordedApsResultFixtures")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
