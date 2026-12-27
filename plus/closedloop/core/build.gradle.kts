plugins {
    id("kmp-test-defaults")
    kotlin("multiplatform")
}

// Pure JVM KMP controller core so :ios:shell:checkMigratedModules stays green while keeping
// the physiological predictor, estimator, and MPC solver free of Android dependencies.
kotlin {
    jvm()

    sourceSets {
        commonMain {
            dependencies {
                implementation(project(":core:data"))
            }
        }
        getByName("commonTest") {
            dependencies {
                implementation(kotlin("test"))
            }
        }
        getByName("jvmTest") {
            dependencies {
                implementation(libs.org.junit.jupiter)
                implementation(libs.com.google.truth)
                runtimeOnly(libs.org.junit.platform.launcher)
            }
        }
    }
}
