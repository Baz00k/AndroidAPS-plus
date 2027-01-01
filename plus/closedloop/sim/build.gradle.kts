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
                implementation(project(":plus:closedloop:core"))
                implementation(project.dependencies.platform(libs.kotlinx.serialization.bom))
                implementation(libs.kotlinx.serialization.json)
                implementation(libs.kotlinx.datetime)
            }
        }
        jvmMain {
            dependencies {
                implementation(project(":database:impl"))
                implementation(project(":database:persistence"))
                implementation(libs.androidx.sqlite.bundled)
                implementation(project.dependencies.platform(libs.kotlinx.coroutines.bom))
                implementation(libs.kotlinx.coroutines.core)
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
val simToolsDir = layout.projectDirectory.dir("tools")

tasks.named<Test>("jvmTest") {
    inputs.dir(recordedFixturesDir)
        .withPropertyName("recordedApsResultFixtures")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(jvmTestResDir)
        .withPropertyName("simJvmTestResources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("aaps.sim.fixturesDir", recordedFixturesDir.absolutePath)
    systemProperty("aaps.sim.resDir", jvmTestResDir.asFile.absolutePath)
    systemProperty("aaps.sim.toolsDir", simToolsDir.asFile.absolutePath)
    listOf(
        "aaps.sim.fullCalibration",
        "aaps.sim.mpcComparison",
        "aaps.sim.extremeStress",
        "aaps.sim.chaosBenchmark",
        "aaps.sim.simglucoseCrossCheck",
        "aaps.sim.uvBin"
    ).forEach { prop ->
        System.getProperty(prop)?.let { systemProperty(prop, it) }
    }
}

// On the test classpath, because that is where oref1 is.
tasks.register<JavaExec>("replayCli") {
    group = "verification"
    description = "Reports on a Nightscout export or an androidaps.db copy, see docs/closed-loop/replay.md"
    val test = kotlin.jvm().compilations.getByName("test")
    classpath(test.output.allOutputs, test.runtimeDependencyFiles)
    mainClass = "app.aaps.plus.closedloop.sim.replay.ReplayCli"
    workingDir = rootProject.projectDir
}

tasks.register<JavaExec>("shadowReportCli") {
    group = "verification"
    description = "Reports how the shadow controller's logged decisions differ from the live ones, --args='--help' lists the options"
    val main = kotlin.jvm().compilations.getByName("main")
    classpath(main.output.allOutputs, main.runtimeDependencyFiles)
    mainClass = "app.aaps.plus.closedloop.sim.shadow.ShadowReportCli"
    workingDir = rootProject.projectDir
}
