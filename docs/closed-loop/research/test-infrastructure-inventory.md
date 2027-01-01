# Test infrastructure inventory (AAPS+)

Read-only source snapshot (captured Dec 2026; treat `:line` references as point-in-time pointers and re-verify against current source after rebases). All paths are repo-relative. No Gradle builds or git operations were run.

**Status update:** `:plus:closedloop` (Android library, `testDebugUnitTest`) and the JVM-only KMP modules
`:plus:closedloop:core` and `:plus:closedloop:sim` (`jvmTest` each) are now included in `settings.gradle`; see
[../README.md](../README.md) for the closed-loop module map and canonical commands.

## 1. Gradle module layout and unit-test tasks

Source of module list: `settings.gradle:13-75`. Task mapping: `AGENTS.md:41-43`. CI task comments: `unit-tests.yml:120-129`.

### Android application modules

| Module | Include / plugins | Unit-test task |
|---|---|---|
| `:app` | `settings.gradle:13`; `com.android.application` + `test-app-dependencies` at `app/build.gradle.kts:6,10` | `testFullDebugUnitTest` (`AGENTS.md:42`; `unit-tests.yml:123`) |
| `:wear` | `settings.gradle:14`; `com.android.application` + `test-app-dependencies` at `wear/build.gradle.kts:8,12` | `testFullDebugUnitTest` (`AGENTS.md:42`; `unit-tests.yml:123`) |
| `:wear:watchfacepush` | `settings.gradle:15`; `com.android.application` only at `wear/watchfacepush/build.gradle.kts:5`; `enableKotlin = false` at `wear/watchfacepush/build.gradle.kts:34`; flavours at `wear/watchfacepush/build.gradle.kts:69-106` | No test dependencies or test sources declared; not named as a test module in `AGENTS.md:41-43` (`not found` in its build file) |

### Android library modules

All of these are `com.android.library` modules; each has `android-module-dependencies`. All except `:plus:ui` also apply `test-module-dependencies` (and therefore `testDebugUnitTest`, per `AGENTS.md:42`).

| Module | Include / build file |
|---|---|
| `:plus:calculator` | `settings.gradle:27`; `plus/calculator/build.gradle.kts:2-8` |
| `:plus:home` | `settings.gradle:28`; `plus/home/build.gradle.kts:2-8` |
| `:plus:ui` | `settings.gradle:29`; `plus/ui/build.gradle.kts:2-4` (no `test-module-dependencies`, no test deps/tests) |
| `:pump:combov2` | `settings.gradle:40`; `pump/combov2/build.gradle.kts:2-7` |
| `:pump:combov2:comboctl` | `settings.gradle:41`; `pump/combov2/comboctl/build.gradle.kts:2-5`; hand-wired `src/commonMain`/`src/jvmTest` at `pump/combov2/comboctl/build.gradle.kts:8-17` |
| `:pump:dana:common` | `settings.gradle:42`; `pump/dana/common/build.gradle.kts:2-8` |
| `:pump:dana:danar` | `settings.gradle:43`; `pump/dana/danar/build.gradle.kts:2-7` |
| `:pump:dana:danar:emulator` | `settings.gradle:44`; `pump/dana/danar/emulator/build.gradle.kts:2-5` |
| `:pump:dana:danars` | `settings.gradle:45`; `pump/dana/danars/build.gradle.kts:2-7` |
| `:pump:dana:danars:emulator` | `settings.gradle:46`; `pump/dana/danars/emulator/build.gradle.kts:2-8` |
| `:pump:diaconn` | `settings.gradle:47`; `pump/diaconn/build.gradle.kts:2-8` |
| `:pump:diaconn:emulator` | `settings.gradle:48`; `pump/diaconn/emulator/build.gradle.kts:2-5` |
| `:pump:eopatch` | `settings.gradle:49`; `pump/eopatch/build.gradle.kts:2-11` |
| `:pump:equil` | `settings.gradle:50`; `pump/equil/build.gradle.kts:2-8` |
| `:pump:equil:protocol` | `settings.gradle:51`; `pump/equil/protocol/build.gradle.kts:2-5` |
| `:pump:equil:emulator` | `settings.gradle:52`; `pump/equil/emulator/build.gradle.kts:2-5` |
| `:pump:insight` | `settings.gradle:53`; `pump/insight/build.gradle.kts:2-12` |
| `:pump:medtrum` | `settings.gradle:54`; `pump/medtrum/build.gradle.kts:2-7` |
| `:pump:medtronic` | `settings.gradle:55`; `pump/medtronic/build.gradle.kts:2-7` |
| `:pump:omnipod:common` | `settings.gradle:56`; `pump/omnipod/common/build.gradle.kts:2-7` |
| `:pump:omnipod:dash` | `settings.gradle:57`; `pump/omnipod/dash/build.gradle.kts:2-8` |
| `:pump:omnipod:eros` | `settings.gradle:58`; `pump/omnipod/eros/build.gradle.kts:2-8` |
| `:pump:common` | `settings.gradle:59`; `pump/common/build.gradle.kts:2-7` |
| `:pump:rileylink` | `settings.gradle:60`; `pump/rileylink/build.gradle.kts:2-7` |
| `:pump:carelevo` | `settings.gradle:61`; `pump/carelevo/build.gradle.kts:2-9` |
| `:pump:carelevo:protocol` | `settings.gradle:62`; `pump/carelevo/protocol/build.gradle.kts:2-5` |
| `:pump:carelevo:emulator` | `settings.gradle:63`; `pump/carelevo/emulator/build.gradle.kts:2-6` |
| `:pump:ypsopump` | `settings.gradle:65`; `pump/ypsopump/build.gradle.kts:2-8` |
| `:pump:ypsopump:protocol` | `settings.gradle:66`; `pump/ypsopump/protocol/build.gradle.kts:2-5` |
| `:pump:ypsopump:emulator` | `settings.gradle:67`; `pump/ypsopump/emulator/build.gradle.kts:2-5` |

### Kotlin Multiplatform modules (`kmp-android-library` = Android + `jvm()` + iOS targets)

`kmp-android-library` declares `iosArm64()`, `iosSimulatorArm64()` and `jvm()` at `buildSrc/src/main/kotlin/kmp-android-library.gradle.kts:35-39`. For these modules the unit tasks are `testAndroidHostTest` and `jvmTest` per `AGENTS.md:43`; test source sets/deps are hand-declared in each module's `kotlin { android { withHostTest { } } }` (`kmp-android-library` does not add test deps, `buildSrc/src/main/kotlin/kmp-android-library.gradle.kts:8-9,17-40`; `kmp-test-defaults` only configures test tasks, `buildSrc/src/main/kotlin/kmp-test-defaults.gradle.kts:19-36`).

| Module | Include / build file | `withHostTest` / test source sets |
|---|---|---|
| `:appshell` | `settings.gradle:71`; `appshell/build.gradle.kts:2-4` | `appshell/build.gradle.kts:35-38`, `androidHostTest` at `:75` |
| `:core:graph` | `settings.gradle:17`; `core/graph/build.gradle.kts:3-7` | `core/graph/build.gradle.kts:15-18`, `androidHostTest` at `:51` |
| `:core:interfaces` | `settings.gradle:18`; `core/interfaces/build.gradle.kts:3-9` | `core/interfaces/build.gradle.kts:22`, `iosTest` at `:66`, `commonTest` at `:92`, `androidHostTest` at `:102` |
| `:core:keys` | `settings.gradle:19`; `core/keys/build.gradle.kts:3-5` | `core/keys/build.gradle.kts:19`, `androidHostTest` at `:34` |
| `:core:objects` | `settings.gradle:21`; `core/objects/build.gradle.kts:3-8` | `core/objects/build.gradle.kts:18`, `commonTest` at `:57`, `androidHostTest` at `:62` |
| `:core:ui` | `settings.gradle:23`; `core/ui/build.gradle.kts:3-10` | `core/ui/build.gradle.kts:25`, `commonTest` at `:83`, `androidHostTest` at `:95` |
| `:core:utils` | `settings.gradle:22`; `core/utils/build.gradle.kts:3-5` | `core/utils/build.gradle.kts:12`, `commonTest` at `:65`, `androidHostTest` at `:72` |
| `:database:impl` | `settings.gradle:24`; `database/impl/build.gradle.kts:1-7` | `database/impl/build.gradle.kts:26,32`, `androidHostTest` at `:88`, `jvmTest` at `:109`, `androidDeviceTest` at `:120` |
| `:database:persistence` | `settings.gradle:25`; `database/persistence/build.gradle.kts:1-5` | `database/persistence/build.gradle.kts:11-14`, `commonTest` at `:30`, `androidHostTest` at `:37` |
| `:implementation` | `settings.gradle:26`; `implementation/build.gradle.kts:1-15` | `implementation/build.gradle.kts:26-29`, `commonTest` at `:88`, `iosTest` at `:98`, `androidHostTest` at `:136` |
| `:plugins:aps` | `settings.gradle:30`; `plugins/aps/build.gradle.kts:1-7` | `plugins/aps/build.gradle.kts:16-19`, `commonTest` at `:56`, `androidHostTest` at `:63` |
| `:plugins:automation` | `settings.gradle:31`; `plugins/automation/build.gradle.kts:1-5` | `plugins/automation/build.gradle.kts:14`, `iosTest` at `:56`, `androidHostTest` at `:82` |
| `:plugins:calibration` | `settings.gradle:32`; `plugins/calibration/build.gradle.kts:1-8` | `plugins/calibration/build.gradle.kts:18`, `androidHostTest` at `:52` |
| `:plugins:configuration` | `settings.gradle:33`; `plugins/configuration/build.gradle.kts:1-5` | `plugins/configuration/build.gradle.kts:15`, `androidHostTest` at `:56` |
| `:plugins:constraints` | `settings.gradle:34`; `plugins/constraints/build.gradle.kts:1-8` | `plugins/constraints/build.gradle.kts:20`, `androidHostTest` at `:59` |
| `:plugins:main` | `settings.gradle:35`; `plugins/main/build.gradle.kts:1-4` | `plugins/main/build.gradle.kts:14`, `androidHostTest` at `:38` |
| `:plugins:sensitivity` | `settings.gradle:36`; `plugins/sensitivity/build.gradle.kts:1-6` | `plugins/sensitivity/build.gradle.kts:16`, `androidHostTest` at `:40` |
| `:plugins:smoothing` | `settings.gradle:37`; `plugins/smoothing/build.gradle.kts:1-7` | `plugins/smoothing/build.gradle.kts:17`, `androidHostTest` at `:38` |
| `:plugins:source` | `settings.gradle:38`; `plugins/source/build.gradle.kts:1-5` | `plugins/source/build.gradle.kts:16`, `androidHostTest` at `:55` |
| `:plugins:sync` | `settings.gradle:39`; `plugins/sync/build.gradle.kts:1-5` | `plugins/sync/build.gradle.kts:14`, `commonTest` at `:50`, `iosTest` at `:82`, `androidHostTest` at `:130` |
| `:pump:virtual` | `settings.gradle:64`; `pump/virtual/build.gradle.kts:1-6` | `pump/virtual/build.gradle.kts:16`, `androidHostTest` at `:48` |
| `:shared:impl` | `settings.gradle:69`; `shared/impl/build.gradle.kts:3-5` | `shared/impl/build.gradle.kts:17-20`, `commonTest` at `:39`, `androidHostTest` at `:63` |
| `:shared:tests` | `settings.gradle:70`; `shared/tests/build.gradle.kts:1-6` | No `withHostTest` (`shared/tests/build.gradle.kts:8`); fixture library with `commonMain`/`androidMain` only (`shared/tests/build.gradle.kts:18-45`) |
| `:ui` | `settings.gradle:72`; `ui/build.gradle.kts:1-7` | `ui/build.gradle.kts:15`, `commonTest` at `:67`, `androidHostTest` at `:100` |
| `:workflow` | `settings.gradle:73`; `workflow/build.gradle.kts:1-4` | `workflow/build.gradle.kts:9`, `commonTest` at `:31`, `androidHostTest` at `:41` |

### Kotlin Multiplatform modules without an Android target

| Module | Include / plugins | Targets / unit tasks |
|---|---|---|
| `:core:data` | `settings.gradle:16`; `core/data/build.gradle.kts:1-5` (`kmp-test-defaults`, `kotlin("multiplatform")`) | `jvm(), iosArm64(), iosSimulatorArm64()` at `core/data/build.gradle.kts:8,12-13`; `commonTest` at `:29`, `jvmTest` at `:34`; `jvmTest` task (`AGENTS.md:43`) |
| `:core:nssdk` | `settings.gradle:20`; `core/nssdk/build.gradle.kts:1-5` (`kmp-test-defaults`, `kotlin("multiplatform")`) | `jvm(), iosArm64(), iosSimulatorArm64()` at `core/nssdk/build.gradle.kts:8,12-13`; `commonTest` at `:53`, `jvmTest` at `:58`; `jvmTest` task (`AGENTS.md:43`) |
| `:shared:clientbindings` | `settings.gradle:68`; `shared/clientbindings/build.gradle.kts:1-4` (`kotlin("multiplatform")` only) | `jvm(), iosArm64(), iosSimulatorArm64()` at `shared/clientbindings/build.gradle.kts:32-34`; `commonTest` at `:60`; no `kmp-test-defaults` applied (`shared/clientbindings/build.gradle.kts:1-4`) |
| `:ios:shell` | `settings.gradle:75`; `ios/shell/build.gradle.kts:4-14` (`kotlin("multiplatform")` only) | iOS targets at `ios/shell/build.gradle.kts:182-185`; `iosTest` at `:217-223`; task `iosSimulatorArm64Test` (`ios-ci.yml:191`; `ios-testflight.yml:133`) |

### Plain Kotlin/JVM module

| Module | Include / plugins | Unit-test task |
|---|---|---|
| `:desktop:shell` | `settings.gradle:74`; `kotlin("jvm")` at `desktop/shell/build.gradle.kts:5`; not multiplatform (`desktop/shell/build.gradle.kts:19-20`) | `:desktop:shell:test` (`unit-tests.yml:126-129`; `aaps-plus-ci.yml:74`) |

## 2. Convention plugins under `buildSrc/`

All are precompiled Kotlin script plugins under `buildSrc/src/main/kotlin/`; `buildSrc/build.gradle.kts:1-4` enables them.

| Plugin file | Applies / configures | Test-related content |
|---|---|---|
| `buildSrc/src/main/kotlin/aaps-plus-test-checks.gradle.kts` | Test task checks, applied to every project from `build.gradle.kts:70` | Sets JUnit platform discovery-issue severity to `WARNING` (`:3-5`); adds `src` as an input to every `AbstractTestTask` so cache restores only when fixtures/manifests/sources are unchanged (`:7-12`) |
| `buildSrc/src/main/kotlin/all-open-dependencies.gradle.kts` | Applies only `kotlin("plugin.allopen")` (`:9-11`) and opens `@OpenForTesting` (`:13-15`); usable by KMP modules (`:5-8`) | No test deps |
| `buildSrc/src/main/kotlin/android-app-dependencies.gradle.kts` | `com.android.application` (`:1-3`); SDK/version/viewBinding/buildTypes/compileOptions/lint (`:5-39`) | Debug enables unit-test coverage (`:24-27`); no test deps |
| `buildSrc/src/main/kotlin/android-module-dependencies.gradle.kts` | `com.android.library` (`:1-3`); SDK/minSdk/instrumentation runner/buildTypes/compileOptions/lint; `buildConfig = false`, `viewBinding = true` (`:5-38`) | Debug enables unit-test coverage (`:17-20`); no test deps |
| `buildSrc/src/main/kotlin/compose-test-module-dependencies.gradle.kts` | `com.android.library` (`:13-15`) | Adds Compose UI JUnit4, Robolectric, vintage engine runtime, Compose UI test manifest debug (`:17-20`); opt-in for Robolectric Compose tests (`:1-11`) |
| `buildSrc/src/main/kotlin/jacoco-aggregation.gradle.kts` | Root `jacoco` plugin (`:1-3`); registers `jacocoAllDebugReport` (`:25-163`); handles KMP class/exec dirs (`:68-108`, `:153-160`) | No test deps |
| `buildSrc/src/main/kotlin/jacoco-app-dependencies.gradle.kts` | `com.android.application` + `jacoco` (`:6-9`); registers per-variant `test…UnitTestCoverage` tasks (`:26-59`, `:98-144`) | No test deps |
| `buildSrc/src/main/kotlin/jacoco-module-dependencies.gradle.kts` | `com.android.library` + `jacoco` (`:6-9`); registers per-variant coverage tasks (`:31-64`, `:103-149`); comment notes it cannot be used beside the multiplatform plugin (`:11-14`) | No test deps |
| `buildSrc/src/main/kotlin/kmp-android-library.gradle.kts` | Applies `kmp-test-defaults`, `kotlin("multiplatform")`, `com.android.kotlin.multiplatform.library` (`:11-15`); configures android compileSdk/minSdk/lint (`:17-30`); declares `iosArm64()`, `iosSimulatorArm64()`, `jvm()` (`:35-39`) | Inherits test-task config from `kmp-test-defaults`; does **not** add test source sets or test deps (module must call `withHostTest` and declare deps, `:8-9`) |
| `buildSrc/src/main/kotlin/kmp-test-defaults.gradle.kts` | Test task defaults for multiplatform modules (`:4-18`) | `useJUnitPlatform()`, `failOnNoDiscoveredTests = false`, `maxParallelForks`, `maxHeapSize = "1536m"`, CI-aware test logging (`:19-36`); no dependencies |
| `buildSrc/src/main/kotlin/test-app-dependencies.gradle.kts` | `com.android.application` (`:4-6`) | Adds `kotlin("test")`, JUnit Jupiter/api/launcher, Mockito Jupiter/Kotlin, Joda, Truth, JSONAssert, coroutines-test (`:8-19`), androidTest deps (`:20-23`); JUnit Platform/logging/parallel/heap (`:26-51`); `isReturnDefaultValues`, `isIncludeAndroidResources`, packaging excludes (`:53-67`) |
| `buildSrc/src/main/kotlin/test-module-dependencies.gradle.kts` | `com.android.library` (`:4-6`) | Same test deps as app (`:8-19`), androidTest deps including Mockito Android/Kotlin/coroutines-test (`:20-25`); JUnit Platform/logging/parallel/heap (`:28-58`); unit test options and packaging (`:60-75`) |

**Plugin for a new multiplatform library module:** apply `id("kmp-android-library")` (`buildSrc/src/main/kotlin/kmp-android-library.gradle.kts:11-15`), plus `id("all-open-dependencies")` if Mockito must mock `@OpenForTesting` classes (`all-open-dependencies.gradle.kts:1-15`). It already applies `kmp-test-defaults` (`kmp-android-library.gradle.kts:12`). A KMP module *without* an Android target applies `kmp-test-defaults` + `kotlin("multiplatform")` directly, as `:core:data` and `:core:nssdk` do (`core/data/build.gradle.kts:1-5`; `core/nssdk/build.gradle.kts:1-5`).

## 3. Template module build files

Newest addition cannot be fixed from file timestamps; no git history was read. `README.md:11-18` lists AAPS+'s additions in the order home screen, calculator, YpsoPump (in development); `docs/ypsopump.md:3` says YpsoPump support is still in development. Quoting `:pump:ypsopump` as the newest AAPS+ addition, and `:plus:calculator` alongside as the newest `plus/` module.

### `pump/ypsopump/build.gradle.kts` (full)

```kotlin
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.ksp)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.metro)
    id("android-module-dependencies")
    id("test-module-dependencies")
    id("jacoco-module-dependencies")
}

android {
    namespace = "app.aaps.pump.ypsopump"

    // The bench probe is test code only: its JVM tests and its on-phone entry point share it.
    sourceSets {
        getByName("test").kotlin.directories.add("src/benchProbe/kotlin")
        getByName("androidTest").kotlin.directories.add("src/benchProbe/kotlin")
    }
}

ksp {
    arg("room.incremental", "true")
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    api(project(":pump:ypsopump:protocol"))
    implementation(project(":core:data"))
    implementation(project(":core:interfaces"))
    implementation(project(":core:keys"))
    implementation(project(":core:ui"))
    implementation(project(":core:utils"))
    // The in-tree emulator, picked by the `emulate_ypsopump` option (YpsoBindings).
    implementation(project(":pump:ypsopump:emulator"))

    implementation(libs.androidx.room.runtime)
    ksp(libs.androidx.room.compiler)

    testImplementation(project(":shared:tests"))
    testImplementation(project(":pump:ypsopump:emulator"))
    // The shared Bluetooth transport contract runs on Robolectric, a JUnit 4 runner.
    testImplementation(libs.org.robolectric)
    testRuntimeOnly(libs.org.junit.vintage.engine)
}
```

Plugins declared: `android.library`, `ksp`, `compose.compiler`, `metro`, `android-module-dependencies`, `test-module-dependencies`, `jacoco-module-dependencies` (`pump/ypsopump/build.gradle.kts:1-9`). Source sets: adds `src/benchProbe/kotlin` to `test` and `androidTest` (`pump/ypsopump/build.gradle.kts:14-18`).

### `plus/calculator/build.gradle.kts` (full, for comparison)

```kotlin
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
    namespace = "app.aaps.plus.calculator"
}

dependencies {
    implementation(project(":core:data"))
    implementation(project(":core:interfaces"))
    implementation(project(":core:keys"))
    implementation(project(":core:objects"))
    implementation(project(":core:ui"))
    implementation(project(":plus:ui"))
    implementation(project(":ui"))

    testImplementation(project(":shared:tests"))
}
```

Plugins declared: `android.library`, `compose.compiler`, `metro`, `android-module-dependencies`, `test-module-dependencies`, `compose-test-module-dependencies`, `jacoco-module-dependencies` (`plus/calculator/build.gradle.kts:1-9`). Source sets: none declared beyond default Android source sets; test fixture dependency is `testImplementation(project(":shared:tests"))` (`plus/calculator/build.gradle.kts:24`).

## 4. Test libraries in the version catalog

Catalog: `gradle/libs.versions.toml`. No `mockk`, `assertj` or `turbine` alias exists in the catalog (searched `gradle/libs.versions.toml:44-248` and all `*.kts`/`*.kt`; only `kotlintest-runner-junit5` appears at `gradle/libs.versions.toml:201`, used by `pump/combov2/comboctl/build.gradle.kts:37`). `kotlin-test` has no catalog alias; modules use `kotlin("test")` (`core/data/build.gradle.kts:31`; `buildSrc/src/main/kotlin/test-module-dependencies.gradle.kts:9`; `buildSrc/src/main/kotlin/test-app-dependencies.gradle.kts:9`).

| Alias | Catalog line (version) | Provided to / declared directly in |
|---|---|---|
| `org-junit-jupiter` | `gradle/libs.versions.toml:176` (JUnit `6.1.3`, `:8`) | Conventions: `test-app-dependencies.gradle.kts:10` (applied by `:app`, `:wear`), `test-module-dependencies.gradle.kts:10` (applied by every Android library except `:plus:ui`). KMP direct: `appshell:77`, `core/data:36`, `core/graph:53`, `core/interfaces:104`, `core/keys:36`, `core/nssdk:61`, `core/objects:66`, `core/ui:97`, `core/utils:74`, `database/impl:91,112`, `database/persistence:39`, `implementation:145`, `plugins/aps:70`, `plugins/automation:91`, `plugins/calibration:56`, `plugins/configuration:61`, `plugins/constraints:69`, `plugins/main:43`, `plugins/sensitivity:43`, `plugins/smoothing:41`, `plugins/source:60`, `plugins/sync:137`, `pump/virtual:51`, `shared/impl:65`, `ui:106`, `workflow:46` |
| `org-junit-jupiter-api` | `gradle/libs.versions.toml:177` | Conventions: `test-app-dependencies.gradle.kts:11`, `test-module-dependencies.gradle.kts:11`; `shared/tests` exports as `api` (`shared/tests/build.gradle.kts:37`). KMP direct: same modules as Jupiter above (`appshell:78`, `core/graph:54`, `core/interfaces:105`, `core/keys:37`, `core/nssdk:62`, `core/objects:67`, `core/ui:98`, `core/utils:75`, `database/impl:92,113`, `database/persistence:40`, `implementation:146`, `plugins/aps:71`, `plugins/automation:92`, `plugins/calibration:57`, `plugins/configuration:62`, `plugins/constraints:70`, `plugins/main:44`, `plugins/sensitivity:44`, `plugins/smoothing:42`, `plugins/source:61`, `plugins/sync:138`, `pump/virtual:52`, `shared/impl:66`, `ui:107`, `workflow:47`) |
| `org-junit-jupiter-engine` | `gradle/libs.versions.toml:178` | Direct: `pump/combov2/comboctl/build.gradle.kts:38` |
| `org-junit-platform-launcher` | `gradle/libs.versions.toml:179` | Conventions: `test-app-dependencies.gradle.kts:12`, `test-module-dependencies.gradle.kts:12`. KMP direct: `appshell:93`, `core/data:38`, `core/graph:63`, `core/interfaces:111`, `core/keys:39`, `core/nssdk:63`, `core/objects:74`, `core/ui:109`, `core/utils:83`, `database/impl:101,116`, `database/persistence:42`, `implementation:159`, `plugins/aps:86`, `plugins/automation:105`, `plugins/calibration:68`, `plugins/configuration:74`, `plugins/constraints:82`, `plugins/main:53`, `plugins/sensitivity:53`, `plugins/smoothing:51`, `plugins/source:77`, `plugins/sync:155`, `pump/virtual:63`, `shared/impl:72`, `ui:116`, `workflow:55` |
| `org-junit-vintage-engine` | `gradle/libs.versions.toml:180` | Conventions: `compose-test-module-dependencies.gradle.kts:19`. KMP Robolectric modules: `appshell:92`, `core/graph:62`, `core/ui:108`, `implementation:158`, `plugins/aps:85`, `plugins/automation:104`, `plugins/calibration:67`, `plugins/configuration:73`, `plugins/constraints:81`, `plugins/main:52`, `plugins/sensitivity:52`, `plugins/smoothing:50`, `plugins/source:76`, `plugins/sync:154`, `pump/virtual:62`, `ui:115`; Android libraries: `pump/dana/danars:27`, `pump/diaconn:43`, `pump/equil:35`, `pump/medtrum:27`, `pump/ypsopump:43`, `wear:253` |
| `junit-junit` (JUnit 4) | `gradle/libs.versions.toml:182` (4.13.2; comment `:181` says vintage brings same version) | `shared/tests/build.gradle.kts:42` (`compileOnly`) |
| `org-robolectric` | `gradle/libs.versions.toml:183` (4.18.1) | Convention `compose-test-module-dependencies.gradle.kts:18` (applied by `plus/calculator`, `plus/home`, `pump/carelevo`, `pump/eopatch`, `pump/insight`: `plus/calculator/build.gradle.kts:7`, `plus/home/build.gradle.kts:7`, `pump/carelevo/build.gradle.kts:8`, `pump/eopatch/build.gradle.kts:10`, `pump/insight/build.gradle.kts:11`). Direct KMP: `appshell:89`, `core/graph:60`, `core/ui:104`, `implementation:154`, `plugins/aps:80`, `plugins/automation:97`, `plugins/calibration:64`, `plugins/configuration:67`, `plugins/constraints:75`, `plugins/source:70`, `plugins/sync:146`, `ui:113`; direct Android: `pump/dana/danars:26`, `pump/diaconn:42`, `pump/equil:34`, `pump/medtrum:26`, `pump/ypsopump:42`, `wear:252`; `compileOnly` in `shared/tests/build.gradle.kts:41` |
| `org-mockito-junit-jupiter` | `gradle/libs.versions.toml:171` (Mockito `5.25.0`, `:7`) | Conventions: `test-app-dependencies.gradle.kts:13`, `test-module-dependencies.gradle.kts:13`. KMP direct + `shared/tests` `api`: `shared/tests/build.gradle.kts:36`; `appshell:79`, `core/graph:55`, `core/interfaces:108`, `core/objects:68`, `core/ui:99`, `database/impl:93`, `implementation:147`, `plugins/aps:72`, `plugins/automation:93`, `plugins/calibration:58`, `plugins/configuration:63`, `plugins/constraints:71`, `plugins/main:45`, `plugins/sensitivity:45`, `plugins/smoothing:43`, `plugins/source:62`, `plugins/sync:139`, `pump/virtual:53`, `shared/impl:67`, `ui:108`, `workflow:48` |
| `org-mockito-kotlin` | `gradle/libs.versions.toml:172` (6.4.0) | Conventions: `test-app-dependencies.gradle.kts:14`, `test-module-dependencies.gradle.kts:14`. KMP direct: `appshell:80`, `core/graph:56`, `core/interfaces:107`, `core/nssdk:65`, `core/objects:69`, `core/ui:100`, `core/utils:77`, `database/impl:94,125`, `database/persistence:41`, `implementation:148`, `plugins/aps:73`, `plugins/automation:94`, `plugins/calibration:59`, `plugins/configuration:64`, `plugins/constraints:72`, `plugins/main:46`, `plugins/sensitivity:46`, `plugins/smoothing:44`, `plugins/source:63`, `plugins/sync:140,168`, `pump/virtual:54`, `shared/impl:68`, `ui:109`, `workflow:49`; `shared/tests` uses `implementation` (`shared/tests/build.gradle.kts:38`) |
| `org-mockito-android` | `gradle/libs.versions.toml:170` | Convention androidTest: `test-module-dependencies.gradle.kts:23`; direct androidTest: `plugins/sync/build.gradle.kts:167` |
| `com-google-truth` | `gradle/libs.versions.toml:69` (1.4.5) | Conventions: `test-app-dependencies.gradle.kts:16` (test and androidTest `:22`), `test-module-dependencies.gradle.kts:16` (androidTest `:22`). KMP direct: `appshell:81`, `core/data:37`, `core/graph:57`, `core/interfaces:106`, `core/keys:38`, `core/nssdk:64`, `core/objects:70`, `core/ui:101`, `core/utils:76`, `database/impl:95,114,124`, `implementation:150`, `plugins/aps:74`, `plugins/automation:95`, `plugins/calibration:60`, `plugins/configuration:65`, `plugins/constraints:73`, `plugins/main:47`, `plugins/sensitivity:47`, `plugins/smoothing:45`, `plugins/source:64`, `plugins/sync:141,166`, `pump/virtual:55`, `shared/impl:69`, `ui:110`, `workflow:50` |
| `org-skyscreamer-jsonassert` | `gradle/libs.versions.toml:189` (1.5.3) | Conventions: `test-app-dependencies.gradle.kts:17`, `test-module-dependencies.gradle.kts:17`. Direct: `app/build.gradle.kts:227` (androidTest), `database/impl/build.gradle.kts:100`, `implementation/build.gradle.kts:151`, `plugins/automation/build.gradle.kts:103`, `plugins/sync/build.gradle.kts:145` |
| `kotlinx-coroutines-test` | `gradle/libs.versions.toml:95` (BOM `:84`, version 1.11.0) | Conventions: `test-app-dependencies.gradle.kts:18`, `test-module-dependencies.gradle.kts:18`, androidTest `:25`. KMP direct: `app:228` (androidTest), `appshell:82`, `core/graph:58`, `core/interfaces:96,109`, `core/nssdk:66`, `core/objects:71`, `core/ui:102`, `database/impl:96,115,126`, `database/persistence:33`, `implementation:91,141`, `ios/shell:221`, `plugins/aps:59,75`, `plugins/automation:96`, `plugins/calibration:61`, `plugins/configuration:66`, `plugins/constraints:74`, `plugins/main:48`, `plugins/sensitivity:48`, `plugins/smoothing:46`, `plugins/source:65`, `plugins/sync:85,142,169`, `pump/virtual:56`, `shared/impl:42`, `ui:70,111`, `workflow:34,51` |
| `org-json-android` (test-only `org.json` oracle) | `gradle/libs.versions.toml:195` | `core/data/build.gradle.kts:40`, `core/objects/build.gradle.kts:73`, `core/utils/build.gradle.kts:82`, `desktop/shell/build.gradle.kts:193` (main), `plugins/aps/build.gradle.kts:83`, `plugins/automation/build.gradle.kts:102`, `plugins/calibration/build.gradle.kts:66`, `plugins/configuration/build.gradle.kts:72`, `plugins/constraints/build.gradle.kts:80`, `plugins/main/build.gradle.kts:51`, `plugins/sensitivity/build.gradle.kts:51`, `plugins/smoothing/build.gradle.kts:49`, `plugins/source/build.gradle.kts:73`, `plugins/sync/build.gradle.kts:151`, `pump/virtual/build.gradle.kts:61`, `ui/build.gradle.kts:105`, `workflow/build.gradle.kts:54` |
| `jetbrains-compose-ui-test-junit4` | `gradle/libs.versions.toml:233` | Convention `compose-test-module-dependencies.gradle.kts:17`; KMP direct: `appshell/build.gradle.kts:88`, `core/graph/build.gradle.kts:59`, `core/ui/build.gradle.kts:103`, `implementation/build.gradle.kts:153`, `plugins/aps/build.gradle.kts:78`, `plugins/automation/build.gradle.kts:98`, `plugins/calibration/build.gradle.kts:62`, `plugins/configuration/build.gradle.kts:68`, `plugins/constraints/build.gradle.kts:76`, `plugins/source/build.gradle.kts:74`, `plugins/sync/build.gradle.kts:147`, `ui/build.gradle.kts:112` |
| `androidx-compose-ui-test-manifest` | `gradle/libs.versions.toml:216` | Convention `compose-test-module-dependencies.gradle.kts:20` (`debugImplementation`); KMP direct: `appshell/build.gradle.kts:91`, `core/graph/build.gradle.kts:61`, `core/ui/build.gradle.kts:107`, `implementation/build.gradle.kts:157`, `plugins/aps/build.gradle.kts:79`, `plugins/automation/build.gradle.kts:99`, `plugins/calibration/build.gradle.kts:63`, `plugins/configuration/build.gradle.kts:69`, `plugins/constraints/build.gradle.kts:77`, `plugins/source/build.gradle.kts:75`, `plugins/sync/build.gradle.kts:148`, `ui/build.gradle.kts:114` |
| `io-kotlintest-runner-junit5` | `gradle/libs.versions.toml:201` (3.4.2) | `pump/combov2/comboctl/build.gradle.kts:37` |

Fixture/fake dependencies of note: `shared/tests` is consumed as `testImplementation(project(":shared:tests"))` by `app` (`app/build.gradle.kts:218`), `plus/calculator` (`plus/calculator/build.gradle.kts:24`), `plus/home` (`plus/home/build.gradle.kts:24`), and many pump modules (e.g. `pump/ypsopump/build.gradle.kts:39`, `pump/ypsopump/protocol/build.gradle.kts:16`). Its `androidMain` exports Mockito Jupiter and JUnit Jupiter API as `api` (`shared/tests/build.gradle.kts:35-38`).

## 5. Existing test fixture patterns

| Pattern | Where / how | Fixture files |
|---|---|---|
| Relative path from module working directory (`File("src/...").readText()`) | Autotune tests read `src/androidHostTest/res/autotune/testN/*.json`: `plugins/aps/src/androidHostTest/kotlin/app/aaps/plugins/aps/autotune/AutotunePrepTest.kt:60,64,66,68,70` (and test2/3 at `:93-103,126-136`), `AutotuneCoreTest.kt:50-51,58,71-74,80,98-99,114`, `AutotuneJsonGoldenTest.kt:173`, `AutotuneCoreZoneTest.kt:61`, `PreppedGlucoseTest.kt:19` | Inputs: `plugins/aps/src/androidHostTest/res/autotune/test1..test4/` (JSON, logs, xlsx, Oref0 text); golden directory: `plugins/aps/src/androidHostTest/res/autotune/golden/` |
| Golden files that self-create and fail on first run | `AutotuneGolden.assertMatches` uses `DIR = "src/androidHostTest/res/autotune/golden"`, writes missing file, then fails intentionally (`plugins/aps/src/androidHostTest/kotlin/app/aaps/plugins/aps/autotune/AutotuneGolden.kt:23-33`); called by golden tests e.g. `AutotuneJsonGoldenTest.kt:174`, `AutotuneFSTest.kt:125`, `AutotunePluginTest.kt:219`; files compared with CRLF normalized (`AutotuneGolden.kt:33`) | `plugins/aps/src/androidHostTest/res/autotune/golden/{files.txt,iob_*.txt,oref_profile.txt,prepped_glucose*.txt,result_rows_*.txt,settings.json,core_*.txt}` |
| Classloader resource (`ClassLoader.getSystemResource("name").readText()`) | `pump/medtronic/src/test/kotlin/app/aaps/pump/medtronic/data/MedtronicHistoryDataUTest.kt:58` (`tbr_data.json`), `:95` (`tbr_data_special.json`) | `pump/medtronic/src/test/resources/` (`tbr_data.json`, `tbr_data_special.json`, `tbr_1724.json`) |
| Snapshot file under `src/testFull/resources` | `app/src/testFull/kotlin/app/aaps/keys/PreferenceKeySnapshotTest.kt:73` reads `app/src/testFull/resources/prefs-schema.txt`; rewrites and fails if changed (`:81-87`) | `app/src/testFull/resources/prefs-schema.txt` |
| Module-relative Room schema JSON | `pump/ypsopump/src/test/kotlin/app/aaps/pump/ypsopump/history/YpsoHistoryLedgerTest.kt:775` reads `schemas/app.aaps.pump.ypsopump.history.YpsoHistoryDatabase/1.json`; schema output path set at `pump/ypsopump/build.gradle.kts:23` | `pump/ypsopump/schemas/` |
| Instrumented test assets for openAPS JS and replay fixtures | `ScriptReader.readFile` opens assets via `InstrumentationRegistry.getInstrumentation().context.assets` (`app/src/androidTest/kotlin/app/aaps/plugins/aps/utils/ScriptReader.kt:10-12`); adapters load JS: `DetermineBasalAdapterAMAJS.kt:98,106,107`, `DetermineBasalAdapterSMBJS.kt:114,122,123`, `DetermineBasalAdapterAutoISFJS.kt:118,126,127`, `DetermineBasalAdapterSMBDynamicISFJS.kt:128,136,137`; replay test reads `results/*.json` from assets (`app/src/androidTest/kotlin/app/aaps/ReplayApsResultsTest.kt:788-795,803`) and optionally from `fileListProvider.resultPath` (`:778-785`) | openAPS JS: `app/src/androidTest/assets/OpenAPSAMA/`, `OpenAPSSMB/`, `OpenAPSSMBAutoISF/`, `OpenAPSSMBDynamicISF/`; replay JSON: `app/src/androidTest/assets/results/*.json` |
| openAPS host/JVM tests | No resource file loads found in `plugins/aps/src/androidHostTest/kotlin/app/aaps/plugins/aps/openAPS*/` or `plugins/aps/src/commonTest/kotlin/app/aaps/plugins/aps/openAPS*/` (`not found`; searched those directories for `File(`, `getResource`, `res/`) | — |
| Room migration schema from instrumented assets | KSP writes schemas to `$projectDir/src/androidDeviceTest/assets` (`database/impl/build.gradle.kts:11-15`); `MigrationTestHelper` opens them (`database/impl/src/androidDeviceTest/kotlin/app/aaps/database/dao/StepsCountDaoTest.kt:70`); JVM tests also read schema files directly (`database/impl/src/jvmTest/kotlin/app/aaps/database/InsulinUpgradeChainTest.kt:123`) | `database/impl/src/androidDeviceTest/assets/app.aaps.database.AppDatabase/*.json` |
| Mocked `AssetManager` with inline JSON (no fixture file) | `plugins/source/src/androidHostTest/kotlin/app/aaps/plugins/source/NotificationReaderPluginTest.kt:19-27` defines inline JSON; mocks `assets.open("notification_reader_packages.json")` at `:56,75`; real asset is `plugins/source/src/androidMain/assets/notification_reader_packages.json` | `plugins/source/src/androidMain/assets/notification_reader_packages.json` |
| Source-tree manifest read as a file | `plugins/automation/src/androidHostTest/kotlin/app/aaps/plugins/automation/AutomationManifestTest.kt:23` reads `src/androidMain/AndroidManifest.xml` | `plugins/automation/src/androidMain/AndroidManifest.xml` |
| `getResourceAsStream` in tests | `not found` in test source sets; only main-source uses are `desktop/shell/src/main/kotlin/app/aaps/desktop/shell/AppIcon.kt:46,61` | — |

Note: the root convention `aaps-plus-test-checks` adds `src` to every test task's inputs because tests read files under `src/` that are not on their classpath (`buildSrc/src/main/kotlin/aaps-plus-test-checks.gradle.kts:7-11`).

## 6. Test doubles (hand-written `Fake*` classes)

| Class / file:line | Fakes / implements | Notes |
|---|---|---|
| `FakeStoreCipher` — `shared/impl/src/commonTest/kotlin/app/aaps/shared/impl/sharedPreferences/FakeStoreCipher.kt:13` | `StoreCipher` | XOR stand-in cipher with two-byte key mark; scriptable `unavailable` exception (`:15-24`) |
| `FakeKeyVault` — `desktop/shell/src/test/kotlin/app/aaps/desktop/shell/secure/FakeKeyVault.kt:9` | `KeyVault` | In-memory key vault; scriptable `failure`, `forgetsWrites`, `returnsOtherBytes`, `loads` (`:14-21`) |
| `FakeGattConnection` — `pump/carelevo/src/test/kotlin/app/aaps/pump/carelevo/ble/gatt/FakeGattConnection.kt:33` | `GattConnection` | In-memory GATT; records writes, scripts notifications/failures (`:35-38`, `:48-75`, `:99-120`) |
| `FakeAaps` — `pump/ypsopump/src/test/kotlin/app/aaps/pump/ypsopump/history/FakeAaps.kt:25` | `PumpSync` | Records boluses/basals/extended/events, journaling, failure hooks; embeds Mockito `PersistenceLayer` (`:29-33`, `:67-119`, `:297-339`) |
| `FakePhoneTime` — `pump/ypsopump/src/test/kotlin/app/aaps/pump/ypsopump/clock/FakePhoneTime.kt:7` | `PhoneTime` | Scriptable clock, elapsed, zone and pause (`:8-17`) |
| `FakeResult` — `pump/ypsopump/src/test/kotlin/app/aaps/pump/ypsopump/YpsoPumpPluginTest.kt:72` | `PumpEnactResult` | Inline class in test file; mutable result fields (`:74-95`) |
| `FakeKeyValueStore` — `implementation/src/commonTest/kotlin/app/aaps/implementation/maintenance/formats/PrefsTransferTest.kt:142` | `KeyValueStore` | Inline class in test file; in-memory preference map (`:144-170`) |
| `FakeKeychain` — `implementation/src/iosTest/kotlin/app/aaps/implementation/protection/FakeKeychain.kt:9` | `Keychain` | In-memory keychain with scriptable `unavailableStatus` (`:11-26`) |
| `FakeOverviewDataCache` — `ui/src/androidHostTest/kotlin/app/aaps/ui/compose/testing/FakeOverviewDataCache.kt:38` | `OverviewDataCache` | In-memory `MutableStateFlow` implementation of all overview flows (`:40-96`) |

Shared test infrastructure module (`:shared:tests`) contains support doubles/helpers not named `Fake*`: `TestBase.kt`, `TestBaseWithProfile.kt`, `BundleMock.kt`, `HardLimitsMock.kt`, `SharedPreferencesMock.kt`, `TextRefStubs.kt`, `TestAapsSchedulers.kt`, `TestPumpPlugin.kt`, `BleTransportContract.kt` (`shared/tests/src/androidMain/kotlin/app/aaps/shared/tests/`), plus `AAPSLoggerTest.kt` in commonMain (`shared/tests/src/commonMain/kotlin/app/aaps/shared/tests/AAPSLoggerTest.kt`).

## 7. CI workflows under `.github/workflows/`

| Workflow file | Name / triggers | Gradle tasks run |
|---|---|---|
| `.github/workflows/aaps-plus-ci.yml` | `AAPS+ CI` (`:1`); `pull_request` types opened/synchronize/reopened/ready_for_review (`:6-7`), `push` main (`:8-9`), `workflow_dispatch` (`:10`) | `./gradlew --console=plain --continue testFullDebugUnitTest testDebugUnitTest jvmTest testAndroidHostTest :desktop:shell:test` (`:73-74`); uploads `**/build/test-results/**/*.xml` and reports on failure (`:75-83`). Doc-only changes filtered out (`:33-44`); draft PRs skip (`:23,48`) |
| `.github/workflows/unit-tests.yml` | `Unit tests (JVM)` (`:1`); `workflow_dispatch` (`:21`), `push` dev/master (`:22-25`), `pull_request` dev/master/o5 (`:26-31`); fork/repository guard (`:60-64`) | `./gradlew --console=plain --no-daemon -Pcoverage testFullDebugUnitTest testDebugUnitTest jvmTest testAndroidHostTest :desktop:shell:test` (`:135-137`); `./gradlew --console=plain --no-daemon jacocoAllDebugReport` (`:143`); comments explain four task names and explicit desktop task (`:120-129`) |
| `.github/workflows/ios-ci.yml` | `iOS CI (Kotlin/Native)` (`:1`); `workflow_dispatch` (`:21`), `push` dev/master with paths (`:27-41`), `pull_request` with paths (`:42-52`) | Compile Apple targets: `./gradlew --console=plain --no-daemon :core:data:compileKotlinIosArm64 :core:data:compileKotlinIosSimulatorArm64 :core:nssdk:compileKotlinIosArm64 :core:nssdk:compileKotlinIosSimulatorArm64 :core:keys:compileKotlinIosArm64 :core:keys:compileKotlinIosSimulatorArm64 :plugins:sync:compileKotlinIosArm64 :plugins:sync:compileKotlinIosSimulatorArm64` (`:140-144`); simulator tests: `./gradlew --console=plain --no-daemon :core:data:iosSimulatorArm64Test :core:nssdk:iosSimulatorArm64Test :core:keys:iosSimulatorArm64Test :core:interfaces:iosSimulatorArm64Test :implementation:iosSimulatorArm64Test :ios:shell:iosSimulatorArm64Test :plugins:sync:iosSimulatorArm64Test :plugins:aps:iosSimulatorArm64Test :plugins:automation:iosSimulatorArm64Test :shared:impl:iosSimulatorArm64Test` (`:188-194`); assert lists at `:220-227`; auto-fails any module with `iosTest` sources not producing results (`:235-248`) |
| `.github/workflows/ios-testflight.yml` | `iOS TestFlight` (`:25`); `workflow_dispatch` (`:28`), `push` tags `ios-testflight-*` (`:29-31`) | `./gradlew --console=plain --no-daemon :ios:shell:iosSimulatorArm64Test :implementation:iosSimulatorArm64Test` (`:132-133`); `./gradlew --console=plain --no-daemon :ios:shell:generateIosVersionXcconfig` (`:152`) |
| `.github/workflows/aaps-plus-pump-scenarios.yml` | `AAPS+ pump scenarios` (`:1`); `pull_request` paths workflow + `.circleci/scenario-worker.sh` (`:12-16`), `push` main same paths (`:17-21`), `workflow_dispatch` (`:22`) | `./gradlew --console=plain :app:assembleFullDebug :app:assembleFullDebugAndroidTest` (`:129`); then emulator/instrumentation steps (`:131+`); scenario classes found from sources, new pump needs no workflow change (`:3-9`) |
| `.github/workflows/aaps-ci.yml` | `AAPS CI` (`:1`); `workflow_dispatch` with `tagName` and `buildVariant` inputs (`:3-62`); checks out upstream tag (`:206-235`) | `./gradlew :app:assemble${{ env.BUILD_VARIANT }} :wear:assemble${{ env.BUILD_VARIANT }} …` (`:273-283`); cleanup job `uses: ./.github/workflows/cleanup-workflow-runs.yml` (`:377-384`); no unit-test tasks |
| `.github/workflows/branch-ci.yml` | `Branch CI` (`:1`); `workflow_dispatch` (`:4`) | `./gradlew :app:assemble${{ env.BUILD_VARIANT }} :wear:assemble${{ env.BUILD_VARIANT }} …` (`:208-218`); cleanup job (`:313+`); no unit-test tasks |
| `.github/workflows/cherry-pick-ci.yml` | `Cherry Pick CI (Pre-release Feature Backport)` (`:1`); `workflow_dispatch` (`:4`) | `./gradlew :app:assemble${{ env.BUILD_VARIANT }} :wear:assemble${{ env.BUILD_VARIANT }} …` (`:280-290`); no unit-test tasks |
| `.github/workflows/pr-ci.yml` | `Pull Request CI(Test)` (`:1`); `workflow_dispatch` (`:4`) | `./gradlew :app:assemble${{ env.BUILD_VARIANT }} :wear:assemble${{ env.BUILD_VARIANT }} …` (`:244-254`); no unit-test tasks |
| `.github/workflows/claude-code-review.yml` | `Claude Code Review` (`:1`); `pull_request_target` types opened/synchronize (`:4-5`), fork guard (`:20`) | No Gradle tasks; runs `anthropics/claude-code-action` (`:39-42`) |
| `.github/workflows/claude.yml` | `Claude Code` (`:1`); `issue_comment` created (`:4-5`), `pull_request_review_comment` created (`:6-7`), `issues` opened/assigned (`:8-9`), `pull_request_review` submitted (`:10-11`); `@claude` guard (`:18-23`) | No Gradle tasks; runs `anthropics/claude-code-action` (`:37-41`) |
| `.github/workflows/cleanup-workflow-runs.yml` | `Cleanup Workflow Runs` (`:1`); `workflow_call` with inputs (`:3-19`) | No Gradle tasks; GitHub API run cleanup (`:28-98`) |
| `.github/workflows/keystore-export.yml` | `CI Keystore Export` (`:1`); `workflow_dispatch` (`:4`) | No Gradle tasks (shell/secret steps at `:26,58,86,91,120,138,155,200`) |

### New-module CI coverage

- **JVM/Android unit tests:** the active fork workflow is `AAPS+ CI` (`.github/workflows/aaps-plus-ci.yml:1-10`; upstream workflows are disabled per comment at `:3` and `docs/rebasing.md:49`). It invokes Gradle root tasks `testFullDebugUnitTest testDebugUnitTest jvmTest testAndroidHostTest :desktop:shell:test` (`.github/workflows/aaps-plus-ci.yml:73-74`). A new multiplatform module listed in `settings.gradle` has its tests run automatically by `jvmTest` and/or `testAndroidHostTest` with **no workflow edit**. A new plain `kotlin("jvm")` module would need its `:module:test` task added explicitly, as `:desktop:shell:test` is (`unit-tests.yml:126-129`; `aaps-plus-ci.yml:74`). `unit-tests.yml` (upstream; triggers only dev/master/o5, `unit-tests.yml:22-31`) uses the same root task list (`:135-136`), so it would pick up the same module if enabled.
- **iOS tests:** `ios-ci.yml` names every `iosSimulatorArm64Test` module explicitly in the run step (`ios-ci.yml:188-194`) and in its `check` list (`ios-ci.yml:220-227`). Its guard scans for any `iosTest` directory with `.kt` files and fails unless results exist (`ios-ci.yml:235-248`), instructing to add the task and `check()` line (`:244`). So a new module with `iosTest` sources requires editing `.github/workflows/ios-ci.yml`. Separately, `:ios:shell` fails its `checkMigratedModules` task if a module declares `iosArm64()` or applies `kmp-android-library` and is absent from `migratedModules` (`ios/shell/build.gradle.kts:64-114`, detection at `:87-99`), so that list must also be edited for such a module.
- **Coverage aggregation:** `jacoco-aggregation` loops over all `subprojects` (`buildSrc/src/main/kotlin/jacoco-aggregation.gradle.kts:67-161`), so a new included module is automatically considered by `jacocoAllDebugReport`; it needs its test task covered by the unit-test invocation above for execution data (`:140-161`).
