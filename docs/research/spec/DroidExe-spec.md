# DroidExe — Full Architecture, Source Code & Engineering Report

> **Mode:** Design & complete source specification only (no project files modified, no Gradle build executed).
> **Package / Application ID:** `com.droidexe.app`
> **Target Baseline Device:** Xiaomi Redmi K20 Pro (`msmnile`, Snapdragon 855, Adreno 640, `arm64-v8a`, Android 11 / API 30, 5.4 GiB usable RAM + 1.0 GiB Swap).
> **Reference Baseline Note:** No `vulkan_report.json` file was attached in this workspace. `HardwareProfiler.kt` below parses real Vulkan Caps Viewer / `vulkaninfo` JSON reports from device storage (or bundled assets) and ships with calibrated Adreno 640 / Snapdragon 855 fallback defaults labeled clearly as reference values until a live report is imported.

---

## Executive Engineering Notes

1. **Android 10+ W^X (`execve`) Constraint (Critical for PRoot / Box64 / Wine):** On Android 10+ (API 29+) targeting API 30+, apps cannot directly `execve()` binaries stored in `context.filesDir` due to SELinux `app_data_file` no-exec policy. **DroidExe** packages `libproot.so`, `libproot_loader.so`, `libbox64.so`, `libbox86.so`, `libtalloc.so`, and the headless X11/compositor binary inside `jniLibs/arm64-v8a/` with `useLegacyPackaging = true` and `android:extractNativeLibs="true"` so Android extracts them into `applicationInfo.nativeLibraryDir` (labeled `apk_data_file` / executable).
2. **`WINEDEBUG` vs `WINEDBG`:** Wine reads **`WINEDEBUG`** (not `WINEDBG`). The launch environment sets `WINEDEBUG=fixme-all` (with an optional strict quiet preset `WINEDEBUG=-all`) so debug logging does not thrash eMMC/UFS storage or consume RAM on 6 GiB devices.
3. **Unrestricted Sideloading vs. Safe Extraction:** `ComponentManager.kt` enforces **no signature, certificate, or allowlist restrictions** when importing `.wcp`, `.tar.xz`, `.zip`, or `.so` drivers/runtimes, while still validating canonical destination paths during archive extraction so malformed entries cannot overwrite Android sandbox root files.
4. **Distribution Note:** Because DroidExe requests `MANAGE_EXTERNAL_STORAGE` and loads unsigned native Vulkan ICDs/runtimes from app storage (standard for standalone emulators such as Winlator and GameHub), it is architected for direct APK / GitHub Releases sideload distribution rather than strict Google Play Store policy compliance.
5. **Pre-Built Upstream Binaries vs. App Source:** Android Studio / Gradle builds the Kotlin, Compose, and JNI/CMake bridge layer (`libdroidexe_native.so`). Heavy upstream toolchains (Ubuntu/Debian PRoot rootfs, Wine/WOW64, Box64/Box86, Mesa Turnip, DXVK, VKD3D, D8VK, CNC DDraw, Wine Mono, Gecko, VC++ Redists, Python 2.7 / 3.x Ren'Py runtimes) are cross-compiled separately in CI (or fetched via `ComponentManager` from GitHub Releases) and bundled as `.tar.xz` / `.wcp` payloads under `app/src/main/assets/runtimes/`.

---

## 0. Upstream Architecture & Target Hardware Baseline

### 0.1 Exact Upstream Source Mapping

| Layer | Upstream Project / Reference | Role in DroidExe |
| :--- | :--- | :--- |
| Container & Android Shell | `brunodev85/winlator` | PRoot container lifecycle, bind mounts, Wine prefix layout, X11 server/compositor plumbing |
| Windows API Layer | `winehq/wine` (Wine / WOW64) | Win32/Win64 syscall translation, PE loader, registry, DirectSound/WASAPI bridge |
| x86 / x86_64 Translation | `ptitSeb/box86` & `ptitSeb/box64` | ARM64 dynamic recompiler (`BOX64_DYNAREC_*`), syscall wrapping, glibc/Vulkan thunking |
| Linux Rootfs | Ubuntu / Debian `arm64` minimal rootfs via PRoot | Runtime libc, fontconfig, ALSA/PulseAudio, mesa/vulkan-loader plumbing |
| Vulkan ICD Override | Mesa **Turnip** (`libvulkan_freedreno.so`) | Open-source Adreno Vulkan driver (`VK_ICD_FILENAMES` override) replacing stock Qualcomm driver |
| D3D → Vulkan | **DXVK** (D3D9/10/11), **VKD3D-Proton** (D3D12), **D8VK** (D3D8), **CNC DDraw** (DirectDraw) | Native Wine DLL overrides (`d3d9`, `d3d10core`, `d3d11`, `dxgi`, `d3d12`, `d3d8`, `ddraw`) |
| Native Ren'Py Layer | `renpy/renpy` Android runtime + **JoiPlay Ren'Py Plugin** architecture | Dual runtime support: Python 2.7 (Ren'Py 6.x–7.x) & Python 3.x (Ren'Py 8.x) + Wine fallback |
| Console UX Pattern | **GameHub Emulator** direct-launch model | Per-title `profile.json`, instant fullscreen execution via `explorer /desktop=DroidExe,<WxH>`, overlay HUD |

### 0.2 Five-Stage Execution Pipeline

```text
+---------------------------------------------------------------------------------+
| STAGE 1: SCAN & CLASSIFY (GameScanner.kt)                                       |
|  - Unity: UnityPlayer.dll / GameAssembly.dll / *_Data/ (Mono vs IL2CPP)         |
|  - Ren'Py: renpy/ + game/*.rpyc|*.rpy (detect Py2.7 / Py3.x + Win32 DLL blocks) |
|  - PE Header: DOS(MZ)->e_lfanew->PE\0\0->COFF Machine (0x014C PE32 / 0x8664+)   |
+----------------------------------------+----------------------------------------+
                                         |
                                         v
+---------------------------------------------------------------------------------+
| STAGE 2: AUTO-PROVISION FOLDERS FIRST (MANAGE_EXTERNAL_STORAGE)                 |
|  - Create game/, game/saves/, AppData/LocalLow/, StreamingAssets/,              |
|    DroidExe/renpy_data/, DroidExe/logs/, DroidExe/shader_cache/                 |
|  - Build lowercase/mixed-case symlink index to defeat Linux case sensitivity    |
+----------------------------------------+----------------------------------------+
                                         |
                                         v
+---------------------------------------------------------------------------------+
| STAGE 3: RESOLVE PROFILE (HardwareProfiler.kt)                                  |
|  - vulkan_report.json + /proc/cpuinfo + /proc/meminfo + thermal zones           |
|  - Merge per-game profile.json overrides -> immutable LaunchEnvironmentJson     |
+----------------------------------------+----------------------------------------+
                                         |
                                         v
+---------------------------------------------------------------------------------+
| STAGE 4: BRANCH EXECUTION (LaunchOrchestrator.kt)                               |
|  [Ren'Py Native] ----(Py2/Py3 compatible, no Win C-ext)---> Android Ren'Py Host |
|         |                                                                       |
|         +--(blocked by .pyd/.dll/native C-ext or user override)--> Wine Path    |
|                                                                                 |
|  [Windows / Unity Direct Launch]                                                |
|    Start headless X11/Vulkan compositor socket -> taskset -c 4-7 (0xF0) ->      |
|    PRoot -> Box64/Box86 + Wine (WINEDLLOVERRIDES, Turnip ICD, DXVK/VKD3D) ->    |
|    wine explorer /desktop=DroidExe,<WxH> "<target.exe>" [Unity flags]           |
+----------------------------------------+----------------------------------------+
                                         |
                                         v
+---------------------------------------------------------------------------------+
| STAGE 5: OVERLAY & CLEAN TEARDOWN (OverlayControls.kt + Native Bridge)          |
|  - Fullscreen HUD (FPS/RAM/Temp/Core load), virtual gamepad, trackpad, keyboard |
|  - On exit/OOM: SIGTERM->SIGKILL process group, flush saves & DXVK cache,       |
|    unlink X11/Pulse sockets, release WakeLock & container flock                 |
+---------------------------------------------------------------------------------+
```

### 0.3 Redmi K20 Pro (Snapdragon 855 / Adreno 640) Calibrated Baseline

| Subsystem | Reference Spec | DroidExe Default Policy |
| :--- | :--- | :--- |
| SoC / Board | Snapdragon 855 (`msmnile`, `arm64-v8a`) | Dynamic detection via `/proc/cpuinfo` & `Build.SUPPORTED_ABIS` |
| Little Cluster (Cores 0–3) | 4× Kryo-4XX-Silver @ max 1.78 GHz | Reserved for Android UI, PulseAudio/AAudio, I/O threads |
| Big Cluster (Cores 4–6) | 3× Kryo-4XX-Gold @ max 2.42 GHz | Pinned for Box64/Wine/Unity worker threads (`0xF0` mask) |
| Prime Core (Core 7) | 1× Kryo-4XX-Gold Prime @ max 2.84 GHz | Pinned for Box64/Wine/Unity main thread (`0xF0` mask; `0x80` optional) |
| Usable RAM + Swap | ~5.4 GiB total (~1.2 GiB free baseline) + 1.0 GiB Swap | `DXVK_STATE_CACHE=1`, shader cache cap 256 MiB, `WINEDEBUG=fixme-all`, aggressive container trim, OOM watchdog threshold 320 MiB available |
| GPU / Vulkan | Adreno 640 | Turnip ICD override preferred when KGSL `/dev/kgsl-3d0` is present; automatic fallback to system Adreno ICD (`libvulkan.adreno.so`) if Turnip fails probe |
| D3D Translation | DXVK 2.x (async/GPL aware) or DXVK 1.10.3 fallback | Auto-select DXVK 1.10.3-async when Vulkan 1.3 or `VK_EXT_graphics_pipeline_library` is absent; enable VKD3D only when timeline semaphores + descriptor indexing + BCn are reported |

---

## 1. Deliverable 1 — Full Gradle, CMake, NDK & Project Tree

### 1.1 Complete Repository Layout

```text
DroidExe/
├── build.gradle.kts
├── settings.gradle.kts
├── gradle.properties
├── gradle/
│   ├── libs.versions.toml
│   └── wrapper/gradle-wrapper.properties
└── app/
    ├── build.gradle.kts
    ├── proguard-rules.pro
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml
        │   ├── assets/
        │   │   ├── profiles/
        │   │   │   └── baseline_adreno640_vulkan_report.json   # Optional sample fallback
        │   │   └── runtimes/                                   # Pre-built upstream payloads
        │   │       ├── manifest.json
        │   │       ├── rootfs_arm64_minimal.tar.xz
        │   │       ├── turnip_adreno_latest.wcp
        │   │       ├── zink_virgl_mesa.tar.xz
        │   │       ├── dxvk_2_4_1.wcp
        │   │       ├── dxvk_1_10_3_legacy.wcp
        │   │       ├── vkd3d_proton_2_13.wcp
        │   │       ├── d8vk_cnc_ddraw.tar.xz
        │   │       ├── wine_mono_gecko_vcredist.tar.xz
        │   │       ├── renpy_py27_runtime.tar.xz
        │   │       └── renpy_py3_runtime.tar.xz
        │   ├── jniLibs/
        │   │   └── arm64-v8a/                                  # Executable via nativeLibraryDir
        │   │       ├── libproot.so
        │   │       ├── libproot_loader.so
        │   │       ├── libtalloc.so
        │   │       ├── libbox64.so
        │   │       ├── libbox86.so
        │   │       ├── libdroidexe_xsrv.so                     # Headless X11/SHM compositor binary
        │   │       └── libpulseaudio_droid.so
        │   ├── cpp/
        │   │   ├── CMakeLists.txt
        │   │   ├── droidexe_native.h
        │   │   ├── droidexe_native.cpp
        │   │   ├── cpu_affinity.c
        │   │   ├── process_bridge.cpp
        │   │   └── x11_surface_bridge.cpp
        │   ├── java/com/droidexe/app/
        │   │   ├── DroidExeApp.kt
        │   │   ├── MainActivity.kt
        │   │   ├── core/
        │   │   │   ├── NativeBridge.kt
        │   │   │   ├── HardwareProfiler.kt
        │   │   │   ├── GameScanner.kt
        │   │   │   ├── LaunchOrchestrator.kt
        │   │   │   └── ComponentManager.kt
        │   │   ├── model/
        │   │   │   └── Models.kt                               # Shared @Serializable data classes
        │   │   ├── ui/
        │   │   │   ├── theme/Theme.kt
        │   │   │   ├── MainScreen.kt
        │   │   │   ├── GameDetailSheet.kt
        │   │   │   ├── ComponentManagerSheet.kt
        │   │   │   ├── OverlayControls.kt
        │   │   │   └── DroidExeViewModel.kt
        │   │   └── runtime/
        │   │       └── RuntimeActivity.kt                      # Fullscreen SurfaceView + Overlay host
        │   └── res/
        │       ├── values/strings.xml
        │       ├── values/themes.xml
        │       ├── mipmap-anydpi-v26/ic_launcher.xml
        │       └── xml/file_paths.xml
        └── test/
            └── java/com/droidexe/app/
                ├── HardwareProfilerTest.kt
                ├── GameScannerTest.kt
                └── LaunchOrchestratorTest.kt
```

### 1.2 `settings.gradle.kts`

```kotlin
pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "DroidExe"
include(":app")
```

### 1.3 Root `build.gradle.kts`

```kotlin
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.google.devtools.ksp) apply false
}
```

### 1.4 `gradle/libs.versions.toml`

> Aligned with this workspace's AGP/Kotlin baseline while adding `kotlinx-serialization`, `commons-compress`, and `xz` needed for `.tar.xz`/`.wcp` extraction and JSON profile serialization.

```toml
[versions]
agp = "9.1.1"
kotlin = "2.4.21"
coreKtx = "1.18.0"
lifecycle = "2.8.7"
activityCompose = "1.10.1"
composeBom = "2026.06.01"
datastorePreferences = "1.1.7"
coroutines = "1.10.2"
serializationJson = "1.8.0"
okhttp = "4.12.0"
commonsCompress = "1.27.1"
xz = "1.10"
junit = "4.13.2"
robolectric = "4.16.1"
androidxCore = "1.6.1"
androidxJunit = "1.3.0"
ksp = "2.3.14"

[libraries]
androidx-core-ktx = { group = "androidx.core", name = "core-ktx", version.ref = "coreKtx" }
androidx-lifecycle-runtime-ktx = { group = "androidx.lifecycle", name = "lifecycle-runtime-ktx", version.ref = "lifecycle" }
androidx-lifecycle-runtime-compose = { group = "androidx.lifecycle", name = "lifecycle-runtime-compose", version.ref = "lifecycle" }
androidx-lifecycle-viewmodel-compose = { group = "androidx.lifecycle", name = "lifecycle-viewmodel-compose", version.ref = "lifecycle" }
androidx-activity-compose = { group = "androidx.activity", name = "activity-compose", version.ref = "activityCompose" }
androidx-compose-bom = { group = "androidx.compose", name = "compose-bom", version.ref = "composeBom" }
androidx-compose-ui = { group = "androidx.compose.ui", name = "ui" }
androidx-compose-ui-graphics = { group = "androidx.compose.ui", name = "ui-graphics" }
androidx-compose-ui-tooling = { group = "androidx.compose.ui", name = "ui-tooling" }
androidx-compose-ui-tooling-preview = { group = "androidx.compose.ui", name = "ui-tooling-preview" }
androidx-compose-material3 = { group = "androidx.compose.material3", name = "material3" }
androidx-compose-material-icons-core = { group = "androidx.compose.material", name = "material-icons-core" }
androidx-compose-material-icons-extended = { group = "androidx.compose.material", name = "material-icons-extended" }
androidx-datastore-preferences = { group = "androidx.datastore", name = "datastore-preferences", version.ref = "datastorePreferences" }
kotlinx-coroutines-core = { group = "org.jetbrains.kotlinx", name = "kotlinx-coroutines-core", version.ref = "coroutines" }
kotlinx-coroutines-android = { group = "org.jetbrains.kotlinx", name = "kotlinx-coroutines-android", version.ref = "coroutines" }
kotlinx-serialization-json = { group = "org.jetbrains.kotlinx", name = "kotlinx-serialization-json", version.ref = "serializationJson" }
okhttp = { group = "com.squareup.okhttp3", name = "okhttp", version.ref = "okhttp" }
okhttp-logging = { group = "com.squareup.okhttp3", name = "logging-interceptor", version.ref = "okhttp" }
commons-compress = { group = "org.apache.commons", name = "commons-compress", version.ref = "commonsCompress" }
tukaani-xz = { group = "org.tukaani", name = "xz", version.ref = "xz" }
junit = { group = "junit", name = "junit", version.ref = "junit" }
robolectric = { group = "org.robolectric", name = "robolectric", version.ref = "robolectric" }
androidx-test-core = { group = "androidx.test", name = "core", version.ref = "androidxCore" }
androidx-junit = { group = "androidx.test.ext", name = "junit", version.ref = "androidxJunit" }
kotlinx-coroutines-test = { group = "org.jetbrains.kotlinx", name = "kotlinx-coroutines-test", version.ref = "coroutines" }

[plugins]
android-application = { id = "com.android.application", version.ref = "agp" }
kotlin-compose = { id = "org.jetbrains.kotlin.plugin.compose", version.ref = "kotlin" }
kotlin-serialization = { id = "org.jetbrains.kotlin.plugin.serialization", version.ref = "kotlin" }
google-devtools-ksp = { id = "com.google.devtools.ksp", version.ref = "ksp" }
```

### 1.5 `app/build.gradle.kts`

```kotlin
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.droidexe.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.droidexe.app"
        minSdk = 30 // Android 11 baseline (MANAGE_EXTERNAL_STORAGE, modern Vulkan)
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        externalNativeBuild {
            cmake {
                cppFlags += listOf("-std=c++20", "-O3", "-fvisibility=hidden", "-Wall")
                arguments += listOf(
                    "-DANDROID_STL=c++_shared",
                    "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON"
                )
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    ndkVersion = "27.2.12479018"

    packaging {
        jniLibs {
            // REQUIRED on Android 10+ so libproot.so / libbox64.so / libbox86.so
            // are extracted to nativeLibraryDir with SELinux exec permission.
            useLegacyPackaging = true
        }
        resources {
            excludes += setOf(
                "META-INF/INDEX.LIST",
                "META-INF/DEPENDENCIES",
                "META-INF/AL2.0",
                "META-INF/LGPL2.1"
            )
        }
    }

    androidResources {
        // Keep pre-compressed runtime archives uncompressed inside APK for zero-copy streaming.
        noCompress += listOf("xz", "wcp", "zst", "tar", "so", "zip")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation(libs.commons.compress)
    implementation(libs.tukaani.xz)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
```

### 1.6 `app/src/main/AndroidManifest.xml`

```xml
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:tools="http://schemas.android.com/tools">

    <uses-permission android:name="android.permission.INTERNET" />
    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
    <uses-permission android:name="android.permission.WAKE_LOCK" />
    <uses-permission android:name="android.permission.VIBRATE" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_SPECIAL_USE" />
    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
    <uses-permission
        android:name="android.permission.MANAGE_EXTERNAL_STORAGE"
        tools:ignore="ScopedStorage" />
    <uses-permission
        android:name="android.permission.READ_EXTERNAL_STORAGE"
        android:maxSdkVersion="32" />
    <uses-permission
        android:name="android.permission.WRITE_EXTERNAL_STORAGE"
        android:maxSdkVersion="29" />

    <uses-feature android:name="android.hardware.vulkan.level" android:version="1" android:required="false" />
    <uses-feature android:name="android.hardware.vulkan.version" android:version="0x401000" android:required="false" />
    <uses-feature android:name="android.hardware.gamepad" android:required="false" />
    <uses-feature android:name="android.hardware.touchscreen" android:required="false" />

    <application
        android:name=".DroidExeApp"
        android:allowBackup="false"
        android:extractNativeLibs="true"
        android:hardwareAccelerated="true"
        android:largeHeap="true"
        android:requestLegacyExternalStorage="true"
        android:supportsRtl="true"
        android:theme="@style/Theme.DroidExe"
        android:label="@string/app_name">

        <activity
            android:name=".MainActivity"
            android:exported="true"
            android:configChanges="orientation|screenSize|screenLayout|keyboard|keyboardHidden|navigation|uiMode"
            android:launchMode="singleTop">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>

        <!-- Dedicated process isolates Wine/PRoot/Box64 crashes & OOM from main UI -->
        <activity
            android:name=".runtime.RuntimeActivity"
            android:exported="false"
            android:process=":runtime"
            android:screenOrientation="sensorLandscape"
            android:configChanges="orientation|screenSize|screenLayout|keyboard|keyboardHidden|navigation|density"
            android:launchMode="singleTask"
            android:theme="@style/Theme.DroidExe.Fullscreen" />

        <provider
            android:name="androidx.core.content.FileProvider"
            android:authorities="${applicationId}.fileprovider"
            android:exported="false"
            android:grantUriPermissions="true">
            <meta-data
                android:name="android.support.FILE_PROVIDER_PATHS"
                android:resource="@xml/file_paths" />
        </provider>
    </application>
</manifest>
```

### 1.7 `app/src/main/res/values/strings.xml`, `themes.xml`, & `res/xml/file_paths.xml`

```xml
<!-- res/values/strings.xml -->
<resources>
    <string name="app_name">DroidExe</string>
    <string name="permission_storage_rationale">All-files access is required to scan Windows/Unity/Ren\'Py folders, auto-create save directories, and resolve symlinks.</string>
</resources>
```

```xml
<!-- res/values/themes.xml -->
<resources>
    <style name="Theme.DroidExe" parent="android:Theme.Material.NoActionBar">
        <item name="android:windowBackground">@android:color/black</item>
    </style>
    <style name="Theme.DroidExe.Fullscreen" parent="Theme.DroidExe">
        <item name="android:windowFullscreen">true</item>
        <item name="android:windowLayoutInDisplayCutoutMode">shortEdges</item>
        <item name="android:windowKeepScreenOn">true</item>
    </style>
</resources>
```

```xml
<!-- res/xml/file_paths.xml -->
<paths>
    <files-path name="logs" path="droidexe/logs/" />
    <cache-path name="temp" path="." />
    <external-path name="external_root" path="." />
</paths>
```

### 1.8 `app/src/main/cpp/CMakeLists.txt`

```cmake
cmake_minimum_required(VERSION 3.22.1)
project(droidexe_native LANGUAGES C CXX)

find_library(log-lib log)
find_library(android-lib android)
find_library(vulkan-lib vulkan)

add_library(droidexe_native SHARED
    droidexe_native.cpp
    cpu_affinity.c
    process_bridge.cpp
    x11_surface_bridge.cpp
)

target_include_directories(droidexe_native PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})

# 16KB ELF page alignment readiness for Android 15+ devices
target_link_options(droidexe_native PRIVATE "-Wl,-z,max-page-size=16384")

target_link_libraries(droidexe_native
    ${log-lib}
    ${android-lib}
    ${vulkan-lib}
)
```

### 1.9 Native C/C++ Bridge (`droidexe_native.h`, `cpu_affinity.c`, `process_bridge.cpp`, `x11_surface_bridge.cpp`, `droidexe_native.cpp`)

```c
/* app/src/main/cpp/droidexe_native.h */
#ifndef DROIDEXE_NATIVE_H
#define DROIDEXE_NATIVE_H

#include <stdint.h>
#include <sys/types.h>

#ifdef __cplusplus
extern "C" {
#endif

int droidexe_set_pid_affinity(pid_t pid, uint64_t cpu_mask);
int droidexe_set_self_affinity(uint64_t cpu_mask);
int droidexe_chmod_recursive_exec(const char* path);
int droidexe_create_symlink(const char* target, const char* link_path);
int droidexe_kill_process_group(pid_t pgid, int grace_ms);
int droidexe_probe_kgsl_device(void);

#ifdef __cplusplus
}
#endif

#endif // DROIDEXE_NATIVE_H
```

```c
/* app/src/main/cpp/cpu_affinity.c */
#define _GNU_SOURCE
#include "droidexe_native.h"

#include <android/log.h>
#include <dirent.h>
#include <errno.h>
#include <sched.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#define TAG "DroidExeAffinity"

static int apply_mask_to_tid(pid_t tid, uint64_t cpu_mask) {
    cpu_set_t cpuset;
    CPU_ZERO(&cpuset);
    int set_count = 0;
    for (int cpu = 0; cpu < 64 && cpu < CPU_SETSIZE; ++cpu) {
        if ((cpu_mask >> cpu) & 1ULL) {
            CPU_SET(cpu, &cpuset);
            set_count++;
        }
    }
    if (set_count == 0) {
        return -EINVAL;
    }
    if (sched_setaffinity(tid, sizeof(cpu_set_t), &cpuset) != 0) {
        return -errno;
    }
    return 0;
}

int droidexe_set_self_affinity(uint64_t cpu_mask) {
    return apply_mask_to_tid(0, cpu_mask);
}

int droidexe_set_pid_affinity(pid_t pid, uint64_t cpu_mask) {
    int rc = apply_mask_to_tid(pid, cpu_mask);
    // Also apply to every thread under /proc/<pid>/task so spawned Box64/Wine/Unity threads pin cleanly.
    char task_dir_path[128];
    snprintf(task_dir_path, sizeof(task_dir_path), "/proc/%d/task", pid);
    DIR* dir = opendir(task_dir_path);
    if (!dir) {
        return rc;
    }
    struct dirent* entry;
    int pinned = 0;
    while ((entry = readdir(dir)) != NULL) {
        if (entry->d_name[0] == '.') continue;
        pid_t tid = (pid_t)atoi(entry->d_name);
        if (tid > 0 && apply_mask_to_tid(tid, cpu_mask) == 0) {
            pinned++;
        }
    }
    closedir(dir);
    __android_log_print(ANDROID_LOG_INFO, TAG,
                        "Pinned pid=%d (%d threads) to mask=0x%llx",
                        pid, pinned, (unsigned long long)cpu_mask);
    return (pinned > 0) ? 0 : rc;
}

int droidexe_probe_kgsl_device(void) {
    return (access("/dev/kgsl-3d0", R_OK | W_OK) == 0) ? 1 : 0;
}
```

```cpp
/* app/src/main/cpp/process_bridge.cpp */
#include "droidexe_native.h"

#include <android/log.h>
#include <cerrno>
#include <csignal>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <unistd.h>

#define TAG "DroidExeProc"

extern "C" int droidexe_chmod_recursive_exec(const char* path) {
    if (!path) return -EINVAL;
    struct stat st{};
    if (lstat(path, &st) != 0) return -errno;
    mode_t mode = st.st_mode | S_IXUSR | S_IRUSR | S_IWUSR | S_IXGRP | S_IRGRP | S_IXOTH | S_IROTH;
    return (chmod(path, mode) == 0) ? 0 : -errno;
}

extern "C" int droidexe_create_symlink(const char* target, const char* link_path) {
    if (!target || !link_path) return -EINVAL;
    struct stat st{};
    if (lstat(link_path, &st) == 0) {
        if (S_ISLNK(st.st_mode)) {
            unlink(link_path);
        } else {
            return EEXIST; // Do not clobber real files/directories
        }
    }
    if (symlink(target, link_path) != 0) {
        __android_log_print(ANDROID_LOG_WARN, TAG,
                            "symlink(%s -> %s) failed: %s",
                            link_path, target, strerror(errno));
        return -errno;
    }
    return 0;
}

extern "C" int droidexe_kill_process_group(pid_t pgid, int grace_ms) {
    if (pgid <= 1) return -EINVAL;
    if (kill(-pgid, SIGTERM) != 0 && errno != ESRCH) {
        return -errno;
    }
    int waited = 0;
    const int step_ms = 50;
    while (waited < grace_ms) {
        if (kill(-pgid, 0) != 0 && errno == ESRCH) {
            return 0;
        }
        usleep(step_ms * 1000);
        waited += step_ms;
    }
    kill(-pgid, SIGKILL);
    int status = 0;
    while (waitpid(-pgid, &status, WNOHANG) > 0) {}
    __android_log_print(ANDROID_LOG_INFO, TAG, "Force-killed pgid=%d after %dms", pgid, grace_ms);
    return 0;
}
```

```cpp
/* app/src/main/cpp/x11_surface_bridge.cpp */
#include <android/log.h>
#include <android/native_window_jni.h>
#include <atomic>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>

#define TAG "DroidExeX11"

namespace {
std::mutex g_window_mutex;
ANativeWindow* g_active_window = nullptr;
std::atomic<int> g_shm_width{1280};
std::atomic<int> g_shm_height{720};
std::atomic<bool> g_frame_running{false};
} // namespace

extern "C" JNIEXPORT void JNICALL
Java_com_droidexe_app_core_NativeBridge_nativeBindSurface(
    JNIEnv* env, jobject /* thiz */, jobject surface, jint width, jint height) {
    std::lock_guard<std::mutex> lock(g_window_mutex);
    if (g_active_window) {
        ANativeWindow_release(g_active_window);
        g_active_window = nullptr;
    }
    if (surface != nullptr) {
        g_active_window = ANativeWindow_fromSurface(env, surface);
        if (g_active_window) {
            ANativeWindow_setBuffersGeometry(
                g_active_window, width, height, WINDOW_FORMAT_RGBA_8888);
            g_shm_width.store(width);
            g_shm_height.store(height);
            g_frame_running.store(true);
            __android_log_print(ANDROID_LOG_INFO, TAG,
                                "Bound ANativeWindow %dx%d", width, height);
        }
    } else {
        g_frame_running.store(false);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_droidexe_app_core_NativeBridge_nativeBlitFrame(
    JNIEnv* env, jobject /* thiz */, jobject direct_rgba_buffer, jint src_width, jint src_height) {
    if (!direct_rgba_buffer || !g_frame_running.load()) return;
    auto* src = static_cast<uint8_t*>(env->GetDirectBufferAddress(direct_rgba_buffer));
    if (!src) return;

    std::lock_guard<std::mutex> lock(g_window_mutex);
    if (!g_active_window) return;

    ANativeWindow_Buffer out{};
    if (ANativeWindow_lock(g_active_window, &out, nullptr) != 0) return;

    const int copy_h = (src_height < out.height) ? src_height : out.height;
    const int copy_w_bytes = ((src_width < out.width) ? src_width : out.width) * 4;
    auto* dst = static_cast<uint8_t*>(out.bits);
    const int dst_stride_bytes = out.stride * 4;
    const int src_stride_bytes = src_width * 4;

    for (int y = 0; y < copy_h; ++y) {
        std::memcpy(dst + y * dst_stride_bytes, src + y * src_stride_bytes, copy_w_bytes);
    }
    ANativeWindow_unlockAndPost(g_active_window);
}
```

```cpp
/* app/src/main/cpp/droidexe_native.cpp */
#include "droidexe_native.h"

#include <jni.h>
#include <sys/stat.h>
#include <unistd.h>

extern "C" JNIEXPORT jint JNICALL
Java_com_droidexe_app_core_NativeBridge_nativeSetPidAffinity(
    JNIEnv* /* env */, jobject /* thiz */, jint pid, jlong cpu_mask) {
    return droidexe_set_pid_affinity(static_cast<pid_t>(pid), static_cast<uint64_t>(cpu_mask));
}

extern "C" JNIEXPORT jint JNICALL
Java_com_droidexe_app_core_NativeBridge_nativeSetSelfAffinity(
    JNIEnv* /* env */, jobject /* thiz */, jlong cpu_mask) {
    return droidexe_set_self_affinity(static_cast<uint64_t>(cpu_mask));
}

extern "C" JNIEXPORT jint JNICALL
Java_com_droidexe_app_core_NativeBridge_nativeChmodExec(
    JNIEnv* env, jobject /* thiz */, jstring path) {
    const char* c_path = env->GetStringUTFChars(path, nullptr);
    int rc = droidexe_chmod_recursive_exec(c_path);
    env->ReleaseStringUTFChars(path, c_path);
    return rc;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_droidexe_app_core_NativeBridge_nativeCreateSymlink(
    JNIEnv* env, jobject /* thiz */, jstring target, jstring link_path) {
    const char* c_target = env->GetStringUTFChars(target, nullptr);
    const char* c_link = env->GetStringUTFChars(link_path, nullptr);
    int rc = droidexe_create_symlink(c_target, c_link);
    env->ReleaseStringUTFChars(target, c_target);
    env->ReleaseStringUTFChars(link_path, c_link);
    return rc;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_droidexe_app_core_NativeBridge_nativeKillProcessGroup(
    JNIEnv* /* env */, jobject /* thiz */, jint pgid, jint grace_ms) {
    return droidexe_kill_process_group(static_cast<pid_t>(pgid), grace_ms);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_droidexe_app_core_NativeBridge_nativeHasKgsl(
    JNIEnv* /* env */, jobject /* thiz */) {
    return droidexe_probe_kgsl_device() == 1 ? JNI_TRUE : JNI_FALSE;
}
```

### 1.10 `core/NativeBridge.kt` & `model/Models.kt`

```kotlin
package com.droidexe.app.core

import android.view.Surface
import java.nio.ByteBuffer

object NativeBridge {
    private var loaded: Boolean = false

    init {
        runCatching {
            System.loadLibrary("droidexe_native")
            loaded = true
        }
    }

    val isLoaded: Boolean get() = loaded

    fun setPidAffinity(pid: Int, cpuMask: Long): Int =
        if (loaded) nativeSetPidAffinity(pid, cpuMask) else -1

    fun setSelfAffinity(cpuMask: Long): Int =
        if (loaded) nativeSetSelfAffinity(cpuMask) else -1

    fun chmodExec(path: String): Int =
        if (loaded) nativeChmodExec(path) else -1

    fun createSymlink(target: String, linkPath: String): Int =
        if (loaded) nativeCreateSymlink(target, linkPath) else -1

    fun killProcessGroup(pgid: Int, graceMs: Int = 1500): Int =
        if (loaded) nativeKillProcessGroup(pgid, graceMs) else -1

    fun hasKgsl(): Boolean =
        if (loaded) nativeHasKgsl() else false

    fun bindSurface(surface: Surface?, width: Int, height: Int) {
        if (loaded) nativeBindSurface(surface, width, height)
    }

    fun blitFrame(rgbaBuffer: ByteBuffer, srcWidth: Int, srcHeight: Int) {
        if (loaded) nativeBlitFrame(rgbaBuffer, srcWidth, srcHeight)
    }

    private external fun nativeSetPidAffinity(pid: Int, cpuMask: Long): Int
    private external fun nativeSetSelfAffinity(cpuMask: Long): Int
    private external fun nativeChmodExec(path: String): Int
    private external fun nativeCreateSymlink(target: String, linkPath: String): Int
    private external fun nativeKillProcessGroup(pgid: Int, graceMs: Int): Int
    private external fun nativeHasKgsl(): Boolean
    private external fun nativeBindSurface(surface: Surface?, width: Int, height: Int)
    private external fun nativeBlitFrame(rgbaBuffer: ByteBuffer, srcWidth: Int, srcHeight: Int)
}
```

```kotlin
package com.droidexe.app.model

import kotlinx.serialization.Serializable

@Serializable
enum class EngineType {
    UNITY_MONO,
    UNITY_IL2CPP,
    RENPY_PY2,
    RENPY_PY3,
    WIN32_EXE,
    WIN64_EXE,
    UNKNOWN
}

@Serializable
enum class PeArchitecture { X86_32, X86_64, ARM64, UNKNOWN }

@Serializable
enum class LaunchBackend {
    AUTO,
    RENPY_NATIVE,
    WINE_BOX64,
    WINE_BOX86,
    WINE_WOW64
}

@Serializable
enum class GraphicsDriverMode {
    AUTO_TURNIP_PREFERRED,
    TURNIP_FORCE,
    SYSTEM_VULKAN,
    ZINK_GL,
    VIRGL_GL
}

@Serializable
enum class D3dWrapperMode {
    AUTO,
    DXVK_LATEST,
    DXVK_LEGACY_ASYNC,
    VKD3D_PROTON,
    D8VK,
    CNC_DDRAW,
    WINED3D_GL
}

@Serializable
enum class Box64Preset {
    STABILITY,
    COMPATIBILITY,
    PERFORMANCE,
    UNITY_TUNED
}

@Serializable
enum class ThemeMode {
    DARK_AMOLED,
    LIGHT,
    SYSTEM_DEFAULT
}

@Serializable
data class CpuCoreSpec(
    val id: Int,
    val partHex: String,
    val maxFreqKhz: Long,
    val clusterName: String
)

@Serializable
data class CpuTopology(
    val hardwareName: String,
    val coreCount: Int,
    val littleCores: List<Int>,
    val bigCores: List<Int>,
    val primeCores: List<Int>,
    val recommendedPerformanceMaskHex: String,
    val recommendedIoCores: List<Int>,
    val cores: List<CpuCoreSpec>
) {
    val recommendedPerformanceMask: Long
        get() = recommendedPerformanceMaskHex.removePrefix("0x").toLongOrNull(16) ?: 0xF0L
}

@Serializable
data class MemoryProfile(
    val memTotalMiB: Long,
    val memAvailableMiB: Long,
    val swapTotalMiB: Long,
    val swapFreeMiB: Long,
    val isLowRamClass: Boolean,
    val recommendedShaderCacheCapMiB: Int,
    val oomKillGuardMiB: Int
)

@Serializable
data class VulkanCapabilities(
    val source: String,
    val deviceName: String,
    val vendorId: String,
    val deviceId: String,
    val apiVersion: String,
    val apiMajor: Int,
    val apiMinor: Int,
    val driverVersion: String,
    val driverName: String,
    val timelineSemaphores: Boolean,
    val transformFeedback: Boolean,
    val textureCompressionBC: Boolean,
    val graphicsPipelineLibrary: Boolean,
    val descriptorIndexing: Boolean,
    val dynamicRendering: Boolean,
    val subgroupOps: Boolean,
    val extensions: List<String>,
    val hasKgslNode: Boolean
)

@Serializable
data class HardwareSnapshot(
    val deviceModel: String,
    val board: String,
    val abi: String,
    val sdkInt: Int,
    val cpu: CpuTopology,
    val memory: MemoryProfile,
    val vulkan: VulkanCapabilities,
    val thermalCelsius: Float,
    val timestampEpochMs: Long
)

@Serializable
data class PeMetadata(
    val arch: PeArchitecture,
    val isGuiSubsystem: Boolean,
    val isDotNetClr: Boolean,
    val sectionCount: Int
)

@Serializable
data class GameEntry(
    val id: String,
    val title: String,
    val rootDir: String,
    val entryExecutable: String,
    val engine: EngineType,
    val peMetadata: PeMetadata? = null,
    val renpyVersion: String? = null,
    val hasWindowsNativeBlockers: Boolean = false,
    val blockerFiles: List<String> = emptyList(),
    val provisioned: Boolean = false,
    val symlinksCreated: Int = 0,
    val coverImagePath: String? = null,
    val lastPlayedEpochMs: Long = 0L,
    val overrides: GameOverrides = GameOverrides()
)

@Serializable
data class GameOverrides(
    val backend: LaunchBackend = LaunchBackend.AUTO,
    val driverMode: GraphicsDriverMode = GraphicsDriverMode.AUTO_TURNIP_PREFERRED,
    val d3dWrapper: D3dWrapperMode = D3dWrapperMode.AUTO,
    val box64Preset: Box64Preset = Box64Preset.COMPATIBILITY,
    val width: Int = 1280,
    val height: Int = 720,
    val fpsCap: Int = 60,
    val cpuAffinityMaskHex: String? = null,
    val enableDesktopShell: Boolean = false, // GameHub direct launch by default
    val customArgs: String = "",
    val customEnv: Map<String, String> = emptyMap()
)

@Serializable
data class ResolvedLaunchProfile(
    val gameId: String,
    val chosenBackend: LaunchBackend,
    val fallbackBackend: LaunchBackend?,
    val chosenDriver: GraphicsDriverMode,
    val chosenD3dWrapper: D3dWrapperMode,
    val resolutionWidth: Int,
    val resolutionHeight: Int,
    val fpsCap: Int,
    val cpuAffinityMaskHex: String,
    val commandArgs: List<String>,
    val env: Map<String, String>,
    val warnings: List<String>,
    val wineDllOverrides: String,
    val generatedAtEpochMs: Long
)

@Serializable
enum class ComponentCategory {
    TURNIP_ICD,
    DXVK,
    VKD3D,
    D8VK_DDRAW,
    ZINK_VIRGL,
    WINE_EXTRAS,
    RENPY_PY2,
    RENPY_PY3,
    ROOTFS,
    CUSTOM_SO
}

@Serializable
data class InstalledComponent(
    val id: String,
    val name: String,
    val category: ComponentCategory,
    val version: String,
    val installPath: String,
    val source: String, // "bundled", "github", "local_import"
    val sizeBytes: Long,
    val sha256: String,
    val isActive: Boolean = false,
    val installedAtEpochMs: Long = System.currentTimeMillis()
)

@Serializable
data class UpstreamRelease(
    val repo: String,
    val tagName: String,
    val assetName: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val category: ComponentCategory,
    val publishedAt: String
)

@Serializable
data class TelemetrySnapshot(
    val fps: Float = 0f,
    val ramUsedMiB: Long = 0L,
    val ramTotalMiB: Long = 0L,
    val ramAvailableMiB: Long = 0L,
    val thermalCelsius: Float = 0f,
    val activeBackendLabel: String = "",
    val activeDriverLabel: String = "",
    val cpuMaskHex: String = "0xF0",
    val oomWarning: Boolean = false
)
```

---

## 2. Deliverable 2 — `HardwareProfiler.kt`

Parses live `/proc/cpuinfo`, `/sys/devices/system/cpu/cpu*/cpufreq/cpuinfo_max_freq`, `/proc/meminfo`, thermal zones, and `vulkan_report.json` (supporting **Vulkan Caps Viewer** JSON, **`vulkaninfo --json`**, and flat DroidExe JSON formats). Falls back gracefully to the calibrated **Redmi K20 Pro / Snapdragon 855 / Adreno 640** reference baseline if no `vulkan_report.json` file is present yet.

```kotlin
package com.droidexe.app.core

import android.content.Context
import android.os.Build
import com.droidexe.app.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.io.File
import java.util.Locale

class HardwareProfiler(private val context: Context) {

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    /**
     * Collects a complete hardware profile snapshot, preferring an imported
     * vulkan_report.json in app files or external DroidExe folder.
     */
    suspend fun profile(customVulkanReportPath: String? = null): HardwareSnapshot =
        withContext(Dispatchers.IO) {
            val cpu = parseCpuTopology()
            val memory = parseMemoryProfile()
            val vulkan = loadVulkanCapabilities(customVulkanReportPath)
            val tempC = readSoCThermalCelsius()

            HardwareSnapshot(
                deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                board = Build.BOARD.ifBlank { "unknown" },
                abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a",
                sdkInt = Build.VERSION.SDK_INT,
                cpu = cpu,
                memory = memory,
                vulkan = vulkan,
                thermalCelsius = tempC,
                timestampEpochMs = System.currentTimeMillis()
            )
        }

    fun snapshotToJson(snapshot: HardwareSnapshot): String =
        json.encodeToString(snapshot)

    /**
     * Parses /proc/cpuinfo + cpufreq sysfs to distinguish Little, Big, and Prime clusters.
     * Calibrated example (Snapdragon 855 / K20 Pro):
     *   0-3: Kryo-4XX-Silver (<= 1.78 GHz) -> I/O & Audio
     *   4-6: Kryo-4XX-Gold   (<= 2.42 GHz) -> Box64/Wine workers
     *   7  : Kryo-4XX-Prime  (<= 2.84 GHz) -> Box64/Wine/Unity main thread
     * Resulting affinity mask: 0xF0 (cores 4..7).
     */
    fun parseCpuTopology(
        cpuInfoText: String? = readFileOrNull("/proc/cpuinfo"),
        freqOverrideKhz: Map<Int, Long>? = null
    ): CpuTopology {
        val text = cpuInfoText.orEmpty()
        var hardwareName = Build.HARDWARE.ifBlank { "qcom" }
        val corePartMap = linkedMapOf<Int, String>()
        var currentProc = -1

        text.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty()) return@forEach
            val sep = line.indexOf(':')
            if (sep <= 0) return@forEach
            val key = line.substring(0, sep).trim().lowercase(Locale.US)
            val value = line.substring(sep + 1).trim()
            when (key) {
                "processor" -> currentProc = value.toIntOrNull() ?: -1
                "cpu part" -> if (currentProc >= 0) corePartMap[currentProc] = value.lowercase(Locale.US)
                "hardware" -> if (value.isNotBlank()) hardwareName = value
            }
        }

        val coreCount = maxOf(corePartMap.size, Runtime.getRuntime().availableProcessors(), 1)
        val specs = (0 until coreCount).map { cpuId ->
            val maxFreq = freqOverrideKhz?.get(cpuId)
                ?: readMaxFreqKhz(cpuId)
                ?: inferBaselineFreqKhz(cpuId, coreCount)
            val part = corePartMap[cpuId] ?: "unknown"
            CpuCoreSpec(
                id = cpuId,
                partHex = part,
                maxFreqKhz = maxFreq,
                clusterName = "pending"
            )
        }

        val distinctFreqs = specs.map { it.maxFreqKhz }.distinct().sorted()
        val littleThreshold = distinctFreqs.firstOrNull() ?: 1_800_000L
        val primeThreshold = distinctFreqs.lastOrNull() ?: 2_841_600L

        val classified = specs.map { spec ->
            val cluster = when {
                distinctFreqs.size >= 3 && spec.maxFreqKhz >= primeThreshold -> "prime"
                distinctFreqs.size >= 2 && spec.maxFreqKhz > littleThreshold -> "big"
                else -> "little"
            }
            spec.copy(clusterName = cluster)
        }

        val little = classified.filter { it.clusterName == "little" }.map { it.id }
        val big = classified.filter { it.clusterName == "big" }.map { it.id }
        val prime = classified.filter { it.clusterName == "prime" }.map { it.id }

        val perfCores = (big + prime).ifEmpty { classified.map { it.id } }
        var perfMask = 0L
        perfCores.forEach { id -> if (id in 0..63) perfMask = perfMask or (1L shl id) }
        if (perfMask == 0L) perfMask = 0xF0L

        val ioCores = little.ifEmpty { listOf(0) }

        return CpuTopology(
            hardwareName = hardwareName,
            coreCount = coreCount,
            littleCores = little,
            bigCores = big,
            primeCores = prime,
            recommendedPerformanceMaskHex = "0x${perfMask.toString(16).uppercase(Locale.US)}",
            recommendedIoCores = ioCores,
            cores = classified
        )
    }

    /**
     * Parses /proc/meminfo for real RAM + Swap budgets and low-RAM tuning thresholds.
     */
    fun parseMemoryProfile(memInfoText: String? = readFileOrNull("/proc/meminfo")): MemoryProfile {
        val valuesKiB = mutableMapOf<String, Long>()
        memInfoText.orEmpty().lineSequence().forEach { line ->
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size >= 2) {
                val key = parts[0].removeSuffix(":")
                val value = parts[1].toLongOrNull() ?: 0L
                valuesKiB[key] = value
            }
        }

        // Baseline fallback reflects Redmi K20 Pro 6 GiB (5.4 GiB usable + 1.0 GiB Swap)
        val totalMiB = (valuesKiB["MemTotal"] ?: (5_662_310L)) / 1024L
        val availableMiB = (valuesKiB["MemAvailable"] ?: valuesKiB["MemFree"] ?: (1_228_800L)) / 1024L
        val swapTotalMiB = (valuesKiB["SwapTotal"] ?: (1_048_576L)) / 1024L
        val swapFreeMiB = (valuesKiB["SwapFree"] ?: (786_432L)) / 1024L

        val isLowRam = totalMiB <= 6_144L
        val shaderCacheCapMiB = when {
            totalMiB <= 4_200L -> 128
            totalMiB <= 6_144L -> 256
            totalMiB <= 8_400L -> 512
            else -> 1024
        }
        val oomGuardMiB = if (isLowRam) 320 else 480

        return MemoryProfile(
            memTotalMiB = totalMiB,
            memAvailableMiB = availableMiB,
            swapTotalMiB = swapTotalMiB,
            swapFreeMiB = swapFreeMiB,
            isLowRamClass = isLowRam,
            recommendedShaderCacheCapMiB = shaderCacheCapMiB,
            oomKillGuardMiB = oomGuardMiB
        )
    }

    /**
     * Resolves vulkan_report.json from custom path, external DroidExe folder, app files,
     * bundled sample asset, or built-in Adreno 640 reference baseline.
     */
    fun loadVulkanCapabilities(customPath: String? = null): VulkanCapabilities {
        val candidateFiles = buildList {
            if (!customPath.isNullOrBlank()) add(File(customPath))
            add(File(context.filesDir, "droidexe/vulkan_report.json"))
            add(File("/storage/emulated/0/DroidExe/vulkan_report.json"))
        }

        for (file in candidateFiles) {
            if (file.isFile && file.canRead()) {
                val parsed = runCatching {
                    parseVulkanReportJson(file.readText(), file.absolutePath)
                }.getOrNull()
                if (parsed != null) return parsed
            }
        }

        // Check bundled asset report if supplied in APK packaging
        val assetParsed = runCatching {
            context.assets.open("profiles/baseline_adreno640_vulkan_report.json").bufferedReader().use {
                parseVulkanReportJson(it.readText(), "asset://baseline_adreno640_vulkan_report.json")
            }
        }.getOrNull()
        if (assetParsed != null) return assetParsed

        return baselineAdreno640Capabilities()
    }

    /**
     * Universal parser supporting:
     * 1) Vulkan Caps Viewer JSON (properties/features/extensions arrays)
     * 2) vulkaninfo --json (capabilities.device.properties / features)
     * 3) Flat custom JSON
     */
    fun parseVulkanReportJson(rawJson: String, sourceLabel: String): VulkanCapabilities {
        val root = json.parseToJsonElement(rawJson).jsonObject

        // Properties block lookup across known schemas
        val propsObj = root["properties"]?.jsonObject
            ?: root["capabilities"]?.jsonObject?.get("device")?.jsonObject?.get("properties")?.jsonObject?.get("VkPhysicalDeviceProperties")?.jsonObject
            ?: root["deviceInfo"]?.jsonObject
            ?: root

        val deviceName = propsObj.stringOrNull("deviceName")
            ?: propsObj.stringOrNull("name")
            ?: "Adreno (TM) 640"
        val vendorId = propsObj.stringOrNull("vendorID")
            ?: propsObj.stringOrNull("vendorId")
            ?: "0x5143"
        val deviceId = propsObj.stringOrNull("deviceID")
            ?: propsObj.stringOrNull("deviceId")
            ?: "0x06040001"

        val apiVersionRaw = propsObj["apiVersion"]
        val (apiStr, apiMajor, apiMinor) = decodeVulkanApiVersion(apiVersionRaw)
        val driverVersion = propsObj.stringOrNull("driverVersion")
            ?: root.stringOrNull("driverVersion")
            ?: "512.415.0"
        val driverName = propsObj.stringOrNull("driverName")
            ?: root["driverProperties"]?.jsonObject?.stringOrNull("driverName")
            ?: if (deviceName.contains("turnip", ignoreCase = true)) "turnip Mesa driver" else "Qualcomm Adreno"

        // Extension list collection
        val extensions = collectExtensionNames(root)
        val extSet = extensions.map { it.lowercase(Locale.US) }.toSet()

        // Feature blocks lookup
        val featuresObj = root["features"]?.jsonObject
            ?: root["VkPhysicalDeviceFeatures"]?.jsonObject
            ?: root["capabilities"]?.jsonObject?.get("device")?.jsonObject?.get("features")?.jsonObject?.get("VkPhysicalDeviceFeatures")?.jsonObject
        val vk12Obj = root["features12"]?.jsonObject
            ?: root["VkPhysicalDeviceVulkan12Features"]?.jsonObject
            ?: root["core12"]?.jsonObject?.get("features")?.jsonObject
        val vk13Obj = root["features13"]?.jsonObject
            ?: root["VkPhysicalDeviceVulkan13Features"]?.jsonObject
            ?: root["core13"]?.jsonObject?.get("features")?.jsonObject

        val timelineSemaphores = vk12Obj.boolOrNull("timelineSemaphore")
            ?: ("vk_khr_timeline_semaphore" in extSet)
            ?: (apiMajor > 1 || apiMinor >= 2)
        val transformFeedback = featuresObj.boolOrNull("transformFeedback")
            ?: ("vk_ext_transform_feedback" in extSet)
        val textureCompressionBC = featuresObj.boolOrNull("textureCompressionBC") ?: true
        val graphicsPipelineLibrary = ("vk_ext_graphics_pipeline_library" in extSet)
        val descriptorIndexing = vk12Obj.boolOrNull("descriptorIndexing")
            ?: ("vk_ext_descriptor_indexing" in extSet)
        val dynamicRendering = vk13Obj.boolOrNull("dynamicRendering")
            ?: ("vk_khr_dynamic_rendering" in extSet)
        val subgroupOps = (apiMajor > 1 || apiMinor >= 1)

        return VulkanCapabilities(
            source = sourceLabel,
            deviceName = deviceName,
            vendorId = vendorId,
            deviceId = deviceId,
            apiVersion = apiStr,
            apiMajor = apiMajor,
            apiMinor = apiMinor,
            driverVersion = driverVersion,
            driverName = driverName,
            timelineSemaphores = timelineSemaphores,
            transformFeedback = transformFeedback,
            textureCompressionBC = textureCompressionBC,
            graphicsPipelineLibrary = graphicsPipelineLibrary,
            descriptorIndexing = descriptorIndexing,
            dynamicRendering = dynamicRendering,
            subgroupOps = subgroupOps,
            extensions = extensions,
            hasKgslNode = NativeBridge.hasKgsl() || File("/dev/kgsl-3d0").exists()
        )
    }

    /**
     * Resolves an immutable launch-environment recommendation from HardwareSnapshot + GameEntry.
     */
    fun recommendDriver(
        vulkan: VulkanCapabilities,
        hasTurnipInstalled: Boolean,
        override: GraphicsDriverMode
    ): GraphicsDriverMode {
        return when (override) {
            GraphicsDriverMode.TURNIP_FORCE -> GraphicsDriverMode.TURNIP_FORCE
            GraphicsDriverMode.SYSTEM_VULKAN -> GraphicsDriverMode.SYSTEM_VULKAN
            GraphicsDriverMode.ZINK_GL -> GraphicsDriverMode.ZINK_GL
            GraphicsDriverMode.VIRGL_GL -> GraphicsDriverMode.VIRGL_GL
            GraphicsDriverMode.AUTO_TURNIP_PREFERRED -> {
                val isAdreno = vulkan.deviceName.contains("adreno", ignoreCase = true) ||
                    vulkan.vendorId.equals("0x5143", ignoreCase = true)
                when {
                    isAdreno && vulkan.hasKgslNode && hasTurnipInstalled -> GraphicsDriverMode.TURNIP_FORCE
                    else -> GraphicsDriverMode.SYSTEM_VULKAN
                }
            }
        }
    }

    fun recommendD3dWrapper(
        vulkan: VulkanCapabilities,
        driver: GraphicsDriverMode,
        override: D3dWrapperMode
    ): D3dWrapperMode {
        if (override != D3dWrapperMode.AUTO) return override
        if (driver == GraphicsDriverMode.ZINK_GL || driver == GraphicsDriverMode.VIRGL_GL) {
            return D3dWrapperMode.WINED3D_GL
        }
        val usingTurnip = driver == GraphicsDriverMode.TURNIP_FORCE
        return when {
            usingTurnip || (vulkan.apiMajor >= 1 && vulkan.apiMinor >= 3 && vulkan.graphicsPipelineLibrary) ->
                D3dWrapperMode.DXVK_LATEST
            vulkan.apiMajor >= 1 && vulkan.apiMinor >= 1 ->
                D3dWrapperMode.DXVK_LEGACY_ASYNC
            else -> D3dWrapperMode.WINED3D_GL
        }
    }

    fun canRunVkd3d(vulkan: VulkanCapabilities, driver: GraphicsDriverMode): Boolean {
        val modernDriver = driver == GraphicsDriverMode.TURNIP_FORCE ||
            (vulkan.apiMajor >= 1 && vulkan.apiMinor >= 2)
        return modernDriver && vulkan.timelineSemaphores && vulkan.descriptorIndexing && vulkan.textureCompressionBC
    }

    fun readSoCThermalCelsius(): Float {
        val zones = File("/sys/class/thermal").listFiles { f -> f.name.startsWith("thermal_zone") }
            ?: return 36.0f
        var maxTemp = 0f
        for (zone in zones) {
            val type = runCatching { File(zone, "type").readText().trim().lowercase(Locale.US) }.getOrDefault("")
            if (type.contains("cpu") || type.contains("gpu") || type.contains("soc") || type.contains("tsens")) {
                val raw = runCatching { File(zone, "temp").readText().trim().toFloat() }.getOrNull() ?: continue
                val celsius = if (raw > 1000f) raw / 1000f else raw
                if (celsius in 10f..120f && celsius > maxTemp) maxTemp = celsius
            }
        }
        return if (maxTemp > 0f) maxTemp else 36.0f
    }

    /**
     * Reference baseline for Xiaomi Redmi K20 Pro (msmnile, Adreno 640, stock Android 11)
     * used only when no vulkan_report.json file exists on disk.
     */
    private fun baselineAdreno640Capabilities(): VulkanCapabilities = VulkanCapabilities(
        source = "baseline://redmi_k20_pro_adreno640_reference",
        deviceName = "Adreno (TM) 640 (Reference Baseline)",
        vendorId = "0x5143",
        deviceId = "0x06040001",
        apiVersion = "1.1.128",
        apiMajor = 1,
        apiMinor = 1,
        driverVersion = "512.415.0 (stock) / Turnip 24.x (recommended)",
        driverName = "Qualcomm Adreno / Turnip Override Ready",
        timelineSemaphores = false, // Stock 1.1 lacks core timeline semaphores; Turnip enables VK 1.3
        transformFeedback = false,
        textureCompressionBC = true,
        graphicsPipelineLibrary = false,
        descriptorIndexing = false,
        dynamicRendering = false,
        subgroupOps = true,
        extensions = listOf(
            "VK_KHR_swapchain",
            "VK_KHR_external_memory",
            "VK_KHR_external_semaphore",
            "VK_KHR_sampler_ycbcr_conversion",
            "VK_EXT_queue_family_foreign"
        ),
        hasKgslNode = NativeBridge.hasKgsl() || File("/dev/kgsl-3d0").exists()
    )

    private fun decodeVulkanApiVersion(element: JsonElement?): Triple<String, Int, Int> {
        val rawStr = (element as? JsonPrimitive)?.contentOrNull ?: return Triple("1.1.0", 1, 1)
        // Handles dotted string ("1.3.296") or packed uint32 (e.g., 4198528 for 1.1.128)
        if ('.' in rawStr) {
            val parts = rawStr.split(".")
            val maj = parts.getOrNull(0)?.toIntOrNull() ?: 1
            val min = parts.getOrNull(1)?.toIntOrNull() ?: 1
            return Triple(rawStr, maj, min)
        }
        val packed = rawStr.toLongOrNull() ?: return Triple("1.1.0", 1, 1)
        val major = ((packed shr 22) and 0x7FL).toInt()
        val minor = ((packed shr 12) and 0x3FFL).toInt()
        val patch = (packed and 0xFFFL).toInt()
        return Triple("$major.$minor.$patch", major, minor)
    }

    private fun collectExtensionNames(root: JsonObject): List<String> {
        val found = linkedSetOf<String>()
        val extArray = root["extensions"] as? JsonArray
            ?: root["deviceExtensions"] as? JsonArray
            ?: root["capabilities"]?.jsonObject?.get("device")?.jsonObject?.get("extensions") as? JsonArray
        extArray?.forEach { elem ->
            when (elem) {
                is JsonPrimitive -> found += elem.content
                is JsonObject -> elem.stringOrNull("extensionName")?.let { found += it }
                else -> Unit
            }
        }
        return found.toList()
    }

    private fun readMaxFreqKhz(cpuId: Int): Long? =
        readFileOrNull("/sys/devices/system/cpu/cpu$cpuId/cpufreq/cpuinfo_max_freq")
            ?.trim()?.toLongOrNull()

    private fun inferBaselineFreqKhz(cpuId: Int, totalCores: Int): Long {
        if (totalCores == 8) {
            return when (cpuId) {
                in 0..3 -> 1_785_600L // Kryo-4XX-Silver
                in 4..6 -> 2_419_200L // Kryo-4XX-Gold
                else -> 2_841_600L    // Kryo-4XX-Prime
            }
        }
        return 2_000_000L
    }

    private fun readFileOrNull(path: String): String? =
        runCatching { File(path).takeIf { it.isFile && it.canRead() }?.readText() }.getOrNull()

    private fun JsonObject?.stringOrNull(key: String): String? =
        (this?.get(key) as? JsonPrimitive)?.contentOrNull

    private fun JsonObject?.boolOrNull(key: String): Boolean? {
        val p = this?.get(key) as? JsonPrimitive ?: return null
        return p.booleanOrNull ?: p.intOrNull?.let { it != 0 }
    }
}
```

---

## 3. Deliverable 3 — `GameScanner.kt`

Implements **Stage 1 (Scan & Classify)** and **Stage 2 (Auto-Provision Folders First)**:
- Real binary **PE32 / PE32+ / ARM64** header parser (`MZ` → `e_lfanew` → `PE\0\0` → COFF `Machine` + Optional Header `Magic` + Subsystem + .NET CLR directory check).
- **Unity** detector (`UnityPlayer.dll`, `GameAssembly.dll`, `*_Data/`, Mono vs IL2CPP).
- **Ren'Py** detector (`renpy/` + `game/*.rpyc|*.rpy`, Python 2.7 vs Python 3.x heuristic, version extractor from `renpy/vc_version.py` or `__init__.py`, and Windows-native `.dll`/`.pyd`/C-extension blocker detector to trigger Wine fallback).
- **Auto-Provisioner** using `MANAGE_EXTERNAL_STORAGE` that creates `game/`, `game/saves/`, `AppData/LocalLow/`, `StreamingAssets/`, `DroidExe/renpy_data/`, `DroidExe/logs/`, `DroidExe/shader_cache/`, plus a **case-insensitive symlink index** so Windows games looking for `Data/Menu.png` find `data/menu.png`.
- Per-game `profile.json` persistence in `<gameRoot>/DroidExe/profile.json`.

```kotlin
package com.droidexe.app.core

import android.content.Context
import com.droidexe.app.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale

class GameScanner(private val context: Context) {

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    /**
     * Scans a root directory containing one or more game/app folders, classifies each title,
     * auto-provisions missing directories and symlinks, and merges any existing profile.json.
     */
    suspend fun scanLibrary(searchRoots: List<File>): List<GameEntry> = withContext(Dispatchers.IO) {
        val discovered = mutableListOf<GameEntry>()
        val seenIds = mutableSetOf<String>()

        for (root in searchRoots) {
            if (!root.exists() || !root.isDirectory) continue

            // Check if the root itself is a single game folder
            classifyDirectory(root)?.let { entry ->
                if (seenIds.add(entry.id)) discovered += entry
                return@let
            }

            // Otherwise scan direct child directories (depth 1..2)
            root.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }?.forEach { child ->
                val direct = classifyDirectory(child)
                if (direct != null) {
                    if (seenIds.add(direct.id)) discovered += direct
                } else {
                    child.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }?.forEach { grandChild ->
                        classifyDirectory(grandChild)?.let { nested ->
                            if (seenIds.add(nested.id)) discovered += nested
                        }
                    }
                }
            }
        }

        discovered.sortedBy { it.title.lowercase(Locale.US) }
    }

    /**
     * Classifies a single candidate directory using the exact Stage 1 priority:
     *   1) Unity (UnityPlayer.dll / GameAssembly.dll / *_Data/)
     *   2) Ren'Py (renpy/ + game/*.rpyc|*.rpy)
     *   3) Win32 / Win64 .exe (PE header inspection)
     */
    fun classifyDirectory(dir: File): GameEntry? {
        if (!dir.isDirectory) return null
        val files = dir.listFiles().orEmpty()
        if (files.isEmpty()) return null

        val lowerMap = files.associateBy { it.name.lowercase(Locale.US) }
        val exeCandidates = files
            .filter { it.isFile && it.extension.equals("exe", ignoreCase = true) }
            .filterNot { isInstallerOrCrashHelper(it.name) }

        // --- 1. Check Unity ---
        val unityDataDir = files.firstOrNull {
            it.isDirectory && it.name.endsWith("_Data", ignoreCase = true)
        }
        val hasUnityPlayer = lowerMap.containsKey("unityplayer.dll")
        val hasGameAssembly = lowerMap.containsKey("gameassembly.dll")
        if (hasUnityPlayer || hasGameAssembly || unityDataDir != null) {
            val mainExe = selectBestExecutable(exeCandidates, dir.name, unityDataDir)
            if (mainExe != null) {
                val pe = parsePeHeader(mainExe)
                val engine = if (hasGameAssembly) EngineType.UNITY_IL2CPP else EngineType.UNITY_MONO
                val baseEntry = buildEntry(
                    dir = dir,
                    entryExe = mainExe,
                    engine = engine,
                    peMetadata = pe
                )
                return mergeSavedProfile(baseEntry)
            }
        }

        // --- 2. Check Ren'Py ---
        val renpyDir = lowerMap["renpy"]?.takeIf { it.isDirectory }
        val gameDir = lowerMap["game"]?.takeIf { it.isDirectory }
        val hasRenpyScripts = gameDir?.listFiles()?.any { f ->
            f.isFile && (f.extension.equals("rpyc", true) ||
                f.extension.equals("rpy", true) ||
                f.extension.equals("rpa", true))
        } == true

        if (renpyDir != null && hasRenpyScripts) {
            val (engine, versionStr) = detectRenpyPythonVersion(renpyDir, files)
            val blockers = detectRenpyWindowsBlockers(dir, gameDir)
            val mainExe = selectBestExecutable(exeCandidates, dir.name, null)
                ?: File(dir, "${dir.name}.py")
            val pe = if (mainExe.isFile && mainExe.extension.equals("exe", true)) {
                parsePeHeader(mainExe)
            } else null

            val baseEntry = buildEntry(
                dir = dir,
                entryExe = mainExe,
                engine = engine,
                peMetadata = pe,
                renpyVersion = versionStr,
                blockers = blockers
            )
            return mergeSavedProfile(baseEntry)
        }

        // --- 3. Generic Win32 / Win64 .exe ---
        val mainExe = selectBestExecutable(exeCandidates, dir.name, null) ?: return null
        val pe = parsePeHeader(mainExe)
        val engine = when (pe.arch) {
            PeArchitecture.X86_64 -> EngineType.WIN64_EXE
            PeArchitecture.X86_32 -> EngineType.WIN32_EXE
            else -> EngineType.UNKNOWN
        }
        return mergeSavedProfile(
            buildEntry(
                dir = dir,
                entryExe = mainExe,
                engine = engine,
                peMetadata = pe
            )
        )
    }

    /**
     * Parses DOS + COFF + Optional Header of a Windows PE binary without loading it into memory.
     *   0x00: 'M','Z' (0x5A4D)
     *   0x3C: e_lfanew (uint32 LE)
     *   e_lfanew: 'P','E',0,0 (0x00004550)
     *   COFF Machine: 0x014C = i386 (PE32), 0x8664 = AMD64 (PE32+), 0xAA64 = ARM64
     */
    fun parsePeHeader(file: File): PeMetadata {
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                if (raf.length() < 0x40) return PeMetadata(PeArchitecture.UNKNOWN, false, false, 0)

                val dos = ByteArray(0x40)
                raf.readFully(dos)
                val dosBuf = ByteBuffer.wrap(dos).order(ByteOrder.LITTLE_ENDIAN)
                if (dosBuf.getShort(0).toInt() and 0xFFFF != 0x5A4D) {
                    return PeMetadata(PeArchitecture.UNKNOWN, false, false, 0)
                }

                val eLfanew = dosBuf.getInt(0x3C).toLong()
                if (eLfanew <= 0 || eLfanew + 24 > raf.length()) {
                    return PeMetadata(PeArchitecture.UNKNOWN, false, false, 0)
                }

                raf.seek(eLfanew)
                val peHeader = ByteArray(24)
                raf.readFully(peHeader)
                val peBuf = ByteBuffer.wrap(peHeader).order(ByteOrder.LITTLE_ENDIAN)
                if (peBuf.getInt(0) != 0x00004550) {
                    return PeMetadata(PeArchitecture.UNKNOWN, false, false, 0)
                }

                val machine = peBuf.getShort(4).toInt() and 0xFFFF
                val sectionCount = peBuf.getShort(6).toInt() and 0xFFFF
                val optSize = peBuf.getShort(20).toInt() and 0xFFFF

                val arch = when (machine) {
                    0x014C -> PeArchitecture.X86_32
                    0x8664 -> PeArchitecture.X86_64
                    0xAA64 -> PeArchitecture.ARM64
                    else -> PeArchitecture.UNKNOWN
                }

                var isGui = false
                var isDotNet = false
                if (optSize >= 96 && eLfanew + 24 + optSize <= raf.length()) {
                    val optBytes = ByteArray(minOf(optSize, 240))
                    raf.readFully(optBytes)
                    val optBuf = ByteBuffer.wrap(optBytes).order(ByteOrder.LITTLE_ENDIAN)
                    val magic = optBuf.getShort(0).toInt() and 0xFFFF
                    val subsystem = if (optBytes.size >= 70) optBuf.getShort(68).toInt() and 0xFFFF else 0
                    isGui = (subsystem == 2) // IMAGE_SUBSYSTEM_WINDOWS_GUI

                    // CLR Runtime Header is DataDirectory[14]
                    val ddOffset = when (magic) {
                        0x010B -> 96  // PE32
                        0x020B -> 112 // PE32+
                        else -> -1
                    }
                    if (ddOffset >= 0 && optBytes.size >= ddOffset + 14 * 8 + 8) {
                        val clrRva = optBuf.getInt(ddOffset + 14 * 8)
                        val clrSize = optBuf.getInt(ddOffset + 14 * 8 + 4)
                        isDotNet = (clrRva != 0 && clrSize != 0)
                    }
                }

                PeMetadata(arch, isGui, isDotNet, sectionCount)
            }
        }.getOrElse { PeMetadata(PeArchitecture.UNKNOWN, false, false, 0) }
    }

    /**
     * Stage 2: Auto-Provision Folders First.
     * Creates required game/save/AppData/StreamingAssets/Ren'Py dirs and resolves
     * Android/Linux case-sensitivity mismatches via symlinks.
     */
    suspend fun provisionGameFolders(entry: GameEntry): GameEntry = withContext(Dispatchers.IO) {
        val root = File(entry.rootDir)
        if (!root.exists()) root.mkdirs()

        val requiredDirs = buildList {
            add(File(root, "DroidExe"))
            add(File(root, "DroidExe/logs"))
            add(File(root, "DroidExe/shader_cache"))
            add(File(root, "DroidExe/renpy_data"))
            add(File(root, "game"))
            add(File(root, "game/saves"))
            add(File(root, "AppData/LocalLow"))

            if (entry.engine == EngineType.UNITY_MONO || entry.engine == EngineType.UNITY_IL2CPP) {
                val dataDir = root.listFiles()
                    ?.firstOrNull { it.isDirectory && it.name.endsWith("_Data", ignoreCase = true) }
                    ?: File(root, "${File(entry.entryExecutable).nameWithoutExtension}_Data")
                add(dataDir)
                add(File(dataDir, "StreamingAssets"))
                add(File(root, "StreamingAssets"))
            }
        }

        requiredDirs.forEach { dir -> if (!dir.exists()) dir.mkdirs() }

        // Link top-level StreamingAssets <-> <Title>_Data/StreamingAssets when mismatched
        var symlinkCount = 0
        if (entry.engine == EngineType.UNITY_MONO || entry.engine == EngineType.UNITY_IL2CPP) {
            val dataDir = root.listFiles()
                ?.firstOrNull { it.isDirectory && it.name.endsWith("_Data", ignoreCase = true) }
            if (dataDir != null) {
                val innerSa = File(dataDir, "StreamingAssets")
                val outerSa = File(root, "StreamingAssets")
                if (outerSa.isDirectory && innerSa.list().isNullOrEmpty() && !outerSa.list().isNullOrEmpty()) {
                    if (NativeBridge.createSymlink(outerSa.absolutePath, innerSa.absolutePath) == 0) {
                        symlinkCount++
                    }
                }
            }
        }

        // Defeat case-sensitivity on key directories (Game/ -> game/, Renpy/ -> renpy/, Saves/ -> saves/)
        symlinkCount += buildCaseInsensitiveSymlinks(root)

        val updated = entry.copy(provisioned = true, symlinksCreated = symlinkCount)
        saveGameProfile(updated)
        updated
    }

    fun saveGameProfile(entry: GameEntry) {
        runCatching {
            val profileFile = File(entry.rootDir, "DroidExe/profile.json")
            profileFile.parentFile?.mkdirs()
            profileFile.writeText(json.encodeToString(entry))
        }
    }

    private fun mergeSavedProfile(fresh: GameEntry): GameEntry {
        val profileFile = File(fresh.rootDir, "DroidExe/profile.json")
        if (!profileFile.isFile) return fresh
        val saved = runCatching {
            json.decodeFromString<GameEntry>(profileFile.readText())
        }.getOrNull() ?: return fresh
        return fresh.copy(
            title = saved.title.ifBlank { fresh.title },
            coverImagePath = saved.coverImagePath ?: fresh.coverImagePath,
            lastPlayedEpochMs = saved.lastPlayedEpochMs,
            provisioned = saved.provisioned,
            symlinksCreated = saved.symlinksCreated,
            overrides = saved.overrides
        )
    }

    private fun buildCaseInsensitiveSymlinks(root: File): Int {
        var created = 0
        val targets = listOf(
            "game" to listOf("Game", "GAME"),
            "game/saves" to listOf("game/Saves", "game/SAVES", "saves", "Saves"),
            "renpy" to listOf("Renpy", "RenPy", "RENPY"),
            "AppData/LocalLow" to listOf("appdata/locallow")
        )
        for ((canonicalRel, aliases) in targets) {
            val canonicalFile = File(root, canonicalRel)
            if (!canonicalFile.exists()) continue
            for (aliasRel in aliases) {
                val aliasFile = File(root, aliasRel)
                if (!aliasFile.exists()) {
                    aliasFile.parentFile?.mkdirs()
                    if (NativeBridge.createSymlink(canonicalFile.absolutePath, aliasFile.absolutePath) == 0) {
                        created++
                    }
                }
            }
        }
        return created
    }

    private fun detectRenpyPythonVersion(renpyDir: File, topFiles: Array<File>): Pair<EngineType, String> {
        val libDir = topFiles.firstOrNull { it.isDirectory && it.name.equals("lib", true) }
        val libNames = libDir?.list().orEmpty().map { it.lowercase(Locale.US) }

        val vcVersionFile = File(renpyDir, "vc_version.py")
        val initFile = File(renpyDir, "__init__.py")
        val rawVersionText = when {
            vcVersionFile.isFile -> runCatching { vcVersionFile.readText() }.getOrDefault("")
            initFile.isFile -> runCatching { initFile.readText().take(4096) }.getOrDefault("")
            else -> ""
        }

        val versionRegex = Regex("""version_tuple\s*=\s*\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)""")
        val match = versionRegex.find(rawVersionText)
        val major = match?.groupValues?.get(1)?.toIntOrNull()
        val versionStr = if (match != null) {
            "${match.groupValues[1]}.${match.groupValues[2]}.${match.groupValues[3]}"
        } else {
            "unknown"
        }

        val hasPy3 = libNames.any { it.contains("py3") || it.contains("python3") } || (major != null && major >= 8)
        val hasPy2 = libNames.any { it.contains("py2") || it.contains("python2") } || (major != null && major in 6..7)

        val engine = when {
            hasPy3 -> EngineType.RENPY_PY3
            hasPy2 -> EngineType.RENPY_PY2
            else -> EngineType.RENPY_PY3
        }
        return engine to versionStr
    }

    /**
     * Scans Ren'Py game/ and lib/ for Windows-only native C extensions (.pyd / custom .dll)
     * that cannot load in the native Android Python runtime, flagging automatic Wine fallback.
     */
    private fun detectRenpyWindowsBlockers(root: File, gameDir: File?): List<String> {
        val blockers = mutableListOf<String>()
        val scanDirs = listOfNotNull(gameDir, File(root, "lib/windows-x86_64"), File(root, "lib/windows-i686"))
        for (dir in scanDirs) {
            if (!dir.isDirectory) continue
            dir.walkTopDown().maxDepth(3).forEach { file ->
                if (file.isFile) {
                    val ext = file.extension.lowercase(Locale.US)
                    if (ext == "pyd" || (dir == gameDir && ext == "dll")) {
                        blockers += file.relativeTo(root).path
                    }
                }
            }
        }
        return blockers.take(25)
    }

    private fun selectBestExecutable(
        candidates: List<File>,
        dirName: String,
        unityDataDir: File?
    ): File? {
        if (candidates.isEmpty()) return null
        // 1. Exact match with Unity <Title>_Data prefix
        unityDataDir?.let { data ->
            val prefix = data.name.removeSuffix("_Data").removeSuffix("_data")
            candidates.firstOrNull { it.nameWithoutExtension.equals(prefix, ignoreCase = true) }
                ?.let { return it }
        }
        // 2. Exact match with folder name
        candidates.firstOrNull { it.nameWithoutExtension.equals(dirName, ignoreCase = true) }
            ?.let { return it }
        // 3. Largest GUI PE binary (avoids small launchers/updaters)
        return candidates.maxByOrNull { f ->
            val peBoost = if (parsePeHeader(f).isGuiSubsystem) 1_000_000_000L else 0L
            peBoost + f.length()
        }
    }

    private fun isInstallerOrCrashHelper(name: String): Boolean {
        val n = name.lowercase(Locale.US)
        return n.contains("unitycrashhandler") ||
            n.startsWith("unins") ||
            n.contains("vcredist") ||
            n.contains("dxsetup") ||
            n.contains("crashreport") ||
            n.contains("setup.exe")
    }

    private fun buildEntry(
        dir: File,
        entryExe: File,
        engine: EngineType,
        peMetadata: PeMetadata? = null,
        renpyVersion: String? = null,
        blockers: List<String> = emptyList()
    ): GameEntry {
        val cover = findCoverImage(dir)
        val idHash = sha256Short(dir.absolutePath)
        val defaultOverrides = when (engine) {
            EngineType.UNITY_MONO, EngineType.UNITY_IL2CPP ->
                GameOverrides(box64Preset = Box64Preset.UNITY_TUNED)
            else -> GameOverrides()
        }
        return GameEntry(
            id = idHash,
            title = prettifyTitle(dir.name),
            rootDir = dir.absolutePath,
            entryExecutable = entryExe.absolutePath,
            engine = engine,
            peMetadata = peMetadata,
            renpyVersion = renpyVersion,
            hasWindowsNativeBlockers = blockers.isNotEmpty(),
            blockerFiles = blockers,
            coverImagePath = cover,
            overrides = defaultOverrides
        )
    }

    private fun findCoverImage(dir: File): String? {
        val preferredNames = listOf("cover.png", "cover.jpg", "poster.png", "icon.png", "header.jpg", "logo.png")
        for (name in preferredNames) {
            val f = File(dir, name)
            if (f.isFile) return f.absolutePath
            val inGame = File(dir, "game/$name")
            if (inGame.isFile) return inGame.absolutePath
            val inGui = File(dir, "game/gui/window_icon.png")
            if (inGui.isFile) return inGui.absolutePath
        }
        return null
    }

    private fun prettifyTitle(raw: String): String =
        raw.replace('_', ' ').replace('-', ' ').trim()

    private fun sha256Short(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return bytes.take(8).joinToString("") { "%02x".format(it) }
    }
}
```

---

## 4. Deliverable 4 — `LaunchOrchestrator.kt`

Implements **Stages 3, 4, and 5** of the execution pipeline:
- Merges `HardwareSnapshot` + `GameEntry` overrides + active `ComponentManager` drivers into an immutable `ResolvedLaunchProfile` JSON (`<gameRoot>/DroidExe/last_launch_profile.json`).
- Branches between **Ren'Py Native (Py 2.7 / Py 3.x)** and **Direct-Launch Wine + PRoot + Box64/Box86** (`explorer /desktop=DroidExe,<WxH> "<target.exe>"`).
- Automatically falls back from Ren'Py Native → Wine if Windows-only `.pyd`/`.dll` blockers exist or the native runtime exits with an error within the startup window.
- Automatically pins heavy Box64/Wine/Unity threads to big+prime cores (`0xF0` on Snapdragon 855), enforces bounded DXVK shader cache caps for 6 GiB devices, runs a live memory/OOM watchdog, and performs full teardown (cache flush, process-group kill, socket unlink, wake-lock release).

```kotlin
package com.droidexe.app.core

import android.content.Context
import android.os.PowerManager
import android.util.Log
import com.droidexe.app.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileLock

sealed class LaunchState {
    data object Idle : LaunchState()
    data class Provisioning(val gameTitle: String) : LaunchState()
    data class ResolvingProfile(val gameTitle: String) : LaunchState()
    data class Starting(val gameTitle: String, val backend: LaunchBackend, val driver: GraphicsDriverMode) : LaunchState()
    data class Running(val profile: ResolvedLaunchProfile, val pid: Int, val isFallback: Boolean) : LaunchState()
    data class FallingBack(val reason: String, val nextBackend: LaunchBackend) : LaunchState()
    data class Stopping(val reason: String) : LaunchState()
    data class Failed(val message: String, val logPath: String?) : LaunchState()
}

class LaunchOrchestrator(
    private val context: Context,
    private val hardwareProfiler: HardwareProfiler,
    private val gameScanner: GameScanner,
    private val componentManager: ComponentManager
) {
    private val tag = "DroidExeLaunch"
    private val json = Json { prettyPrint = true; encodeDefaults = true; ignoreUnknownKeys = true }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<LaunchState>(LaunchState.Idle)
    val state: StateFlow<LaunchState> = _state.asStateFlow()

    private val _telemetry = MutableStateFlow(TelemetrySnapshot())
    val telemetry: StateFlow<TelemetrySnapshot> = _telemetry.asStateFlow()

    private var activeProcess: Process? = null
    private var activeDisplayProcess: Process? = null
    private var activePid: Int = -1
    private var watchdogJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var containerLock: FileLock? = null
    private var containerLockFile: RandomAccessFile? = null

    private val runtimeRoot: File get() = File(context.filesDir, "droidexe/runtimes")
    private val socketDir: File get() = File(context.cacheDir, "droidexe_ipc")
    private val nativeLibDir: File get() = File(context.applicationInfo.nativeLibraryDir)

    /**
     * Stage 3: Pure resolver producing an inspectable, serializable launch profile JSON
     * without starting any child process (also used by GameDetailSheet live preview).
     */
    suspend fun resolveProfile(
        game: GameEntry,
        snapshot: HardwareSnapshot,
        forceBackend: LaunchBackend? = null
    ): ResolvedLaunchProfile = withContext(Dispatchers.IO) {
        val warnings = mutableListOf<String>()
        val ov = game.overrides

        val turnipComponent = componentManager.getActiveComponent(ComponentCategory.TURNIP_ICD)
        val dxvkComponent = componentManager.getActiveComponent(ComponentCategory.DXVK)
        val vkd3dComponent = componentManager.getActiveComponent(ComponentCategory.VKD3D)

        // Choose backend + fallback
        val requestedBackend = forceBackend ?: ov.backend
        val (backend, fallback) = when (requestedBackend) {
            LaunchBackend.AUTO -> when (game.engine) {
                EngineType.RENPY_PY2, EngineType.RENPY_PY3 -> {
                    if (game.hasWindowsNativeBlockers) {
                        warnings += "Windows-only C-extension/DLL detected (${game.blockerFiles.firstOrNull()}); routing straight to Wine."
                        resolveWineBackendForPe(game.peMetadata) to null
                    } else {
                        LaunchBackend.RENPY_NATIVE to resolveWineBackendForPe(game.peMetadata)
                    }
                }
                EngineType.WIN32_EXE -> LaunchBackend.WINE_BOX86 to LaunchBackend.WINE_WOW64
                EngineType.WIN64_EXE, EngineType.UNITY_MONO, EngineType.UNITY_IL2CPP, EngineType.UNKNOWN ->
                    resolveWineBackendForPe(game.peMetadata) to LaunchBackend.WINE_WOW64
            }
            LaunchBackend.RENPY_NATIVE -> LaunchBackend.RENPY_NATIVE to resolveWineBackendForPe(game.peMetadata)
            else -> requestedBackend to null
        }

        val driver = hardwareProfiler.recommendDriver(
            vulkan = snapshot.vulkan,
            hasTurnipInstalled = turnipComponent != null,
            override = ov.driverMode
        )

        var d3dWrapper = hardwareProfiler.recommendD3dWrapper(
            vulkan = snapshot.vulkan,
            driver = driver,
            override = ov.d3dWrapper
        )
        if (d3dWrapper == D3dWrapperMode.VKD3D_PROTON && !hardwareProfiler.canRunVkd3d(snapshot.vulkan, driver)) {
            warnings += "Vulkan timeline semaphores/descriptor indexing missing for VKD3D; downgraded to DXVK."
            d3dWrapper = D3dWrapperMode.DXVK_LEGACY_ASYNC
        }

        if (snapshot.memory.isLowRamClass) {
            warnings += "Low-RAM budget (${snapshot.memory.memTotalMiB} MiB total / ${snapshot.memory.memAvailableMiB} MiB free): bounded shader cache to ${snapshot.memory.recommendedShaderCacheCapMiB} MiB."
        }

        val cpuMaskHex = ov.cpuAffinityMaskHex ?: snapshot.cpu.recommendedPerformanceMaskHex
        val wineDllOverrides = buildWineDllOverrides(d3dWrapper)
        val env = buildEnvironmentMap(
            game = game,
            snapshot = snapshot,
            backend = backend,
            driver = driver,
            d3dWrapper = d3dWrapper,
            cpuMaskHex = cpuMaskHex,
            turnipPath = turnipComponent?.installPath,
            dxvkPath = dxvkComponent?.installPath,
            vkd3dPath = vkd3dComponent?.installPath,
            wineDllOverrides = wineDllOverrides
        )

        val cmd = if (backend == LaunchBackend.RENPY_NATIVE) {
            buildRenpyNativeCommand(game, ov)
        } else {
            buildWineDirectLaunchCommand(game, backend, ov, cpuMaskHex)
        }

        ResolvedLaunchProfile(
            gameId = game.id,
            chosenBackend = backend,
            fallbackBackend = fallback,
            chosenDriver = driver,
            chosenD3dWrapper = d3dWrapper,
            resolutionWidth = ov.width,
            resolutionHeight = ov.height,
            fpsCap = ov.fpsCap,
            cpuAffinityMaskHex = cpuMaskHex,
            commandArgs = cmd,
            env = env,
            warnings = warnings,
            wineDllOverrides = wineDllOverrides,
            generatedAtEpochMs = System.currentTimeMillis()
        )
    }

    /**
     * Full 5-stage launch entry point.
     */
    fun launch(game: GameEntry, forceFallbackWine: Boolean = false) {
        if (_state.value is LaunchState.Running || _state.value is LaunchState.Starting) {
            Log.w(tag, "Launch already active; ignoring duplicate trigger")
            return
        }

        scope.launch {
            try {
                // Stage 1/2: Auto-Provision folders & symlinks first
                _state.value = LaunchState.Provisioning(game.title)
                val provisionedGame = gameScanner.provisionGameFolders(game)
                    .copy(lastPlayedEpochMs = System.currentTimeMillis())
                gameScanner.saveGameProfile(provisionedGame)

                // Stage 3: Profile hardware & resolve environment JSON
                _state.value = LaunchState.ResolvingProfile(provisionedGame.title)
                val snapshot = hardwareProfiler.profile()
                val overrideBackend = if (forceFallbackWine) {
                    resolveWineBackendForPe(provisionedGame.peMetadata)
                } else null
                val profile = resolveProfile(provisionedGame, snapshot, overrideBackend)
                persistLaunchProfile(provisionedGame, profile)

                // Acquire container lock + WakeLock
                acquireContainerLock()
                acquireWakeLock()

                // Stage 4: Execute chosen branch
                executeWithOptionalFallback(provisionedGame, snapshot, profile, isFallback = forceFallbackWine)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e(tag, "Launch failure", t)
                teardown("Launch error: ${t.message}")
                _state.value = LaunchState.Failed(
                    message = t.message ?: "Unknown launch error",
                    logPath = File(game.rootDir, "DroidExe/logs/latest.log").absolutePath
                )
            }
        }
    }

    private suspend fun executeWithOptionalFallback(
        game: GameEntry,
        snapshot: HardwareSnapshot,
        profile: ResolvedLaunchProfile,
        isFallback: Boolean
    ) {
        _state.value = LaunchState.Starting(game.title, profile.chosenBackend, profile.chosenDriver)
        val logFile = File(game.rootDir, "DroidExe/logs/latest.log").apply {
            parentFile?.mkdirs()
            writeText("=== DroidExe Launch Log ===\n${json.encodeToString(profile)}\n\n")
        }

        socketDir.mkdirs()

        // Start headless X11/SHM display compositor for Wine/PRoot launches
        if (profile.chosenBackend != LaunchBackend.RENPY_NATIVE) {
            startHeadlessCompositor(profile.resolutionWidth, profile.resolutionHeight, logFile)
        }

        val pb = ProcessBuilder(profile.commandArgs)
            .directory(File(game.rootDir))
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.appendTo(logFile))
        pb.environment().putAll(profile.env)

        val process = pb.start()
        activeProcess = process
        activePid = extractUnixPid(process)

        // Pin process tree to big+prime cores (e.g., 0xF0 = cores 4-7 on SD855)
        val mask = profile.cpuAffinityMaskHex.removePrefix("0x").toLongOrNull(16) ?: 0xF0L
        if (activePid > 0) {
            NativeBridge.setPidAffinity(activePid, mask)
        }

        _state.value = LaunchState.Running(profile, activePid, isFallback)
        startWatchdog(game, snapshot, profile, logFile)

        val startupWindowStart = System.currentTimeMillis()
        val exitCode = process.waitFor()
        val ranMs = System.currentTimeMillis() - startupWindowStart

        // Automatic fallback: Ren'Py Native failed early -> seamlessly relaunch under Wine
        if (exitCode != 0 &&
            profile.chosenBackend == LaunchBackend.RENPY_NATIVE &&
            profile.fallbackBackend != null &&
            ranMs < 15_000L &&
            !isFallback
        ) {
            Log.w(tag, "Ren'Py native exited with $exitCode after ${ranMs}ms; falling back to ${profile.fallbackBackend}")
            _state.value = LaunchState.FallingBack(
                reason = "Native Ren'Py runtime exited early (code $exitCode)",
                nextBackend = profile.fallbackBackend
            )
            cleanupProcessesOnly()
            val wineProfile = resolveProfile(game, snapshot, forceBackend = profile.fallbackBackend)
            persistLaunchProfile(game, wineProfile)
            executeWithOptionalFallback(game, snapshot, wineProfile, isFallback = true)
            return
        }

        // Automatic driver fallback: Turnip failed early -> retry once with system Adreno Vulkan ICD
        if (exitCode != 0 &&
            profile.chosenDriver == GraphicsDriverMode.TURNIP_FORCE &&
            game.overrides.driverMode == GraphicsDriverMode.AUTO_TURNIP_PREFERRED &&
            ranMs < 10_000L &&
            !isFallback
        ) {
            Log.w(tag, "Turnip ICD exited with $exitCode; retrying with system Vulkan ICD")
            _state.value = LaunchState.FallingBack(
                reason = "Turnip driver probe failed (code $exitCode); switching to system Vulkan ICD",
                nextBackend = profile.chosenBackend
            )
            cleanupProcessesOnly()
            val fallbackGame = game.copy(overrides = game.overrides.copy(driverMode = GraphicsDriverMode.SYSTEM_VULKAN))
            val fallbackProfile = resolveProfile(fallbackGame, snapshot, forceBackend = profile.chosenBackend)
            executeWithOptionalFallback(fallbackGame, snapshot, fallbackProfile, isFallback = true)
            return
        }

        teardown("Process exited (code $exitCode)")
        if (exitCode != 0) {
            _state.value = LaunchState.Failed("Exited with code $exitCode", logFile.absolutePath)
        } else {
            _state.value = LaunchState.Idle
        }
    }

    /**
     * Stage 5: Stop & Clean Teardown.
     * Flushes caches, terminates process groups, unlinks temp IPC sockets, releases WakeLock/flock.
     */
    fun stop(reason: String = "Stopped by user") {
        scope.launch {
            teardown(reason)
            _state.value = LaunchState.Idle
        }
    }

    private fun startHeadlessCompositor(width: Int, height: Int, logFile: File) {
        val xsrvBin = File(nativeLibDir, "libdroidexe_xsrv.so")
        if (!xsrvBin.exists()) {
            Log.w(tag, "libdroidexe_xsrv.so not bundled yet; skipping external X server spawn")
            return
        }
        val socketPath = File(socketDir, "X0")
        if (socketPath.exists()) socketPath.delete()

        val cmd = listOf(
            xsrvBin.absolutePath,
            ":0",
            "-screen", "0", "${width}x${height}x32",
            "-nolisten", "tcp",
            "-noreset",
            "-shm"
        )
        activeDisplayProcess = ProcessBuilder(cmd)
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.appendTo(logFile))
            .apply { environment()["TMPDIR"] = socketDir.absolutePath }
            .start()
    }

    private fun buildRenpyNativeCommand(game: GameEntry, ov: GameOverrides): List<String> {
        val pyBinDir = if (game.engine == EngineType.RENPY_PY2) {
            File(runtimeRoot, "renpy_py2/bin/python")
        } else {
            File(runtimeRoot, "renpy_py3/bin/python3")
        }
        val entryScript = File(game.rootDir, "renpy/main.py")
        return buildList {
            add(pyBinDir.absolutePath)
            add(if (entryScript.exists()) entryScript.absolutePath else game.entryExecutable)
            add("--basedir")
            add(game.rootDir)
            if (ov.customArgs.isNotBlank()) addAll(ov.customArgs.split(" ").filter { it.isNotBlank() })
        }
    }

    private fun buildWineDirectLaunchCommand(
        game: GameEntry,
        backend: LaunchBackend,
        ov: GameOverrides,
        cpuMaskHex: String
    ): List<String> {
        val prootBin = File(nativeLibDir, "libproot.so").absolutePath
        val rootfsDir = File(runtimeRoot, "rootfs_arm64").absolutePath
        val wineBin = when (backend) {
            LaunchBackend.WINE_BOX86 -> "/opt/wine/bin/wine"
            LaunchBackend.WINE_WOW64 -> "/opt/wine-wow64/bin/wine"
            else -> "/opt/wine/bin/wine64"
        }
        val translatorBin = when (backend) {
            LaunchBackend.WINE_BOX86 -> "/usr/local/bin/box86"
            else -> "/usr/local/bin/box64"
        }

        // Map game directory into /mnt/game inside PRoot container
        val relExe = File(game.entryExecutable).name
        val wineExePath = "Z:\\mnt\\game\\$relExe"
        val resFlag = "${ov.width}x${ov.height}"

        val gameArgs = buildList {
            if (game.engine == EngineType.UNITY_MONO || game.engine == EngineType.UNITY_IL2CPP) {
                add("-force-d3d11")
                add("-screen-fullscreen"); add("1")
                add("-popupwindow")
                add("-screen-width"); add(ov.width.toString())
                add("-screen-height"); add(ov.height.toString())
            }
            if (ov.customArgs.isNotBlank()) {
                addAll(ov.customArgs.split(" ").filter { it.isNotBlank() })
            }
        }

        val cpuRange = maskHexToTasksetRange(cpuMaskHex)
        val innerCommand = buildList {
            add("taskset")
            add("-c"); add(cpuRange)
            add(translatorBin)
            add(wineBin)
            if (!ov.enableDesktopShell) {
                // GameHub-style instant fullscreen direct launch
                add("explorer")
                add("/desktop=DroidExe,$resFlag")
            }
            add(wineExePath)
            addAll(gameArgs)
        }

        return listOf(
            prootBin,
            "--kill-on-exit",
            "-0",
            "-r", rootfsDir,
            "-b", "/dev",
            "-b", "/proc",
            "-b", "/sys",
            "-b", "${game.rootDir}:/mnt/game",
            "-b", "${socketDir.absolutePath}:/tmp/.X11-unix",
            "-w", "/mnt/game",
            "/usr/bin/env"
        ) + innerCommand
    }

    private fun buildEnvironmentMap(
        game: GameEntry,
        snapshot: HardwareSnapshot,
        backend: LaunchBackend,
        driver: GraphicsDriverMode,
        d3dWrapper: D3dWrapperMode,
        cpuMaskHex: String,
        turnipPath: String?,
        dxvkPath: String?,
        vkd3dPath: String?,
        wineDllOverrides: String
    ): Map<String, String> = linkedMapOf<String, String>().apply {
        val shaderCacheDir = File(game.rootDir, "DroidExe/shader_cache").apply { mkdirs() }
        val winePrefixDir = File(context.filesDir, "droidexe/wineprefix_default").apply { mkdirs() }

        put("HOME", "/root")
        put("DISPLAY", ":0")
        put("TMPDIR", socketDir.absolutePath)
        put("PROOT_LOADER", File(nativeLibDir, "libproot_loader.so").absolutePath)
        put("PROOT_TMP_DIR", socketDir.absolutePath)
        put("WINEPREFIX", winePrefixDir.absolutePath)
        put("WINEESYNC", "1")
        // Note: Wine uses WINEDEBUG (not WINEDBG). Silences fixme spam to protect RAM & eMMC I/O.
        put("WINEDEBUG", "fixme-all")
        put("WINEDLLOVERRIDES", wineDllOverrides)
        put("PULSE_SERVER", "unix:${socketDir.absolutePath}/pulse")

        // Memory-safe bounded DXVK / Vulkan caches (calibrated for 5.4 GiB usable RAM)
        put("DXVK_STATE_CACHE", "1")
        put("DXVK_STATE_CACHE_PATH", shaderCacheDir.absolutePath)
        put("DXVK_CONFIG", "dxgi.maxFrameRate=${game.overrides.fpsCap};d3d11.maxTessFactor=8")
        put("MESA_SHADER_CACHE_MAX_SIZE", "${snapshot.memory.recommendedShaderCacheCapMiB}M")
        put("VKD3D_CONFIG", "no_upload_hvv")
        put("VKD3D_SHADER_CACHE_PATH", shaderCacheDir.absolutePath)

        // Graphics ICD override
        when (driver) {
            GraphicsDriverMode.TURNIP_FORCE -> {
                val icdJson = turnipPath?.let { File(it, "freedreno_icd.aarch64.json").absolutePath }
                    ?: "/usr/share/vulkan/icd.d/freedreno_icd.aarch64.json"
                put("VK_ICD_FILENAMES", icdJson)
                put("MESA_LOADER_DRIVER_OVERRIDE", "turnip")
                put("TU_DEBUG", "noconform,sysmem") // Safer memory profile on Adreno 640
            }
            GraphicsDriverMode.ZINK_GL -> {
                put("MESA_LOADER_DRIVER_OVERRIDE", "zink")
                put("GALLIUM_DRIVER", "zink")
            }
            GraphicsDriverMode.VIRGL_GL -> {
                put("GALLIUM_DRIVER", "virpipe")
                put("VIRGL_NO_READBACK", "1")
            }
            GraphicsDriverMode.SYSTEM_VULKAN, GraphicsDriverMode.AUTO_TURNIP_PREFERRED -> {
                put("VK_ICD_FILENAMES", "/usr/share/vulkan/icd.d/android_icd.json")
            }
        }

        // Box64 / Box86 tuning presets
        when (game.overrides.box64Preset) {
            Box64Preset.STABILITY -> {
                put("BOX64_DYNAREC_SAFEFLAGS", "2")
                put("BOX64_DYNAREC_FASTNAN", "0")
                put("BOX64_DYNAREC_FASTROUND", "0")
                put("BOX64_DYNAREC_STRONGMEM", "2")
                put("BOX64_DYNAREC_BIGBLOCK", "0")
            }
            Box64Preset.COMPATIBILITY -> {
                put("BOX64_DYNAREC_SAFEFLAGS", "1")
                put("BOX64_DYNAREC_FASTNAN", "1")
                put("BOX64_DYNAREC_FASTROUND", "1")
                put("BOX64_DYNAREC_STRONGMEM", "1")
                put("BOX64_DYNAREC_BIGBLOCK", "1")
            }
            Box64Preset.PERFORMANCE -> {
                put("BOX64_DYNAREC_SAFEFLAGS", "0")
                put("BOX64_DYNAREC_FASTNAN", "1")
                put("BOX64_DYNAREC_FASTROUND", "1")
                put("BOX64_DYNAREC_STRONGMEM", "0")
                put("BOX64_DYNAREC_BIGBLOCK", "3")
                put("BOX64_DYNAREC_WAIT", "0")
            }
            Box64Preset.UNITY_TUNED -> {
                put("BOX64_DYNAREC_SAFEFLAGS", "1")
                put("BOX64_DYNAREC_STRONGMEM", "1")
                put("BOX64_DYNAREC_BIGBLOCK", "1")
                put("BOX64_DYNAREC_CALLRET", "1")
                put("BOX64_DYNAREC_WEAKBARRIER", "1")
                put("MONO_THREADS_PER_CPU", "2")
                put("GC_NPROCS", "2")
                put("UNITY_DISABLE_CRASH_REPORTING", "1")
            }
        }
        put("BOX64_NOBANNER", "1")
        put("BOX64_LOG", "0")

        // Ren'Py Native environment variables
        if (backend == LaunchBackend.RENPY_NATIVE) {
            put("RENPY_SAVEDIR", File(game.rootDir, "game/saves").absolutePath)
            put("RENPY_DATA_DIR", File(game.rootDir, "DroidExe/renpy_data").absolutePath)
            put("RENPY_RENDERER", "gles2")
            put("RENPY_PERFORMANCE_TEST", "0")
        }

        // Custom per-game overrides always win last
        dxvkPath?.let { put("DROIDEXE_DXVK_DIR", it) }
        vkd3dPath?.let { put("DROIDEXE_VKD3D_DIR", it) }
        put("DROIDEXE_CPU_MASK", cpuMaskHex)
        put("DROIDEXE_D3D_WRAPPER", d3dWrapper.name)
        putAll(game.overrides.customEnv)
    }

    private fun buildWineDllOverrides(wrapper: D3dWrapperMode): String = when (wrapper) {
        D3dWrapperMode.DXVK_LATEST, D3dWrapperMode.DXVK_LEGACY_ASYNC ->
            "d3d9,d3d10core,d3d11,dxgi=n;d3d12=b;mscoree,mshtml="
        D3dWrapperMode.VKD3D_PROTON ->
            "d3d12,d3d12core,dxgi,d3d11,d3d10core,d3d9=n;mscoree,mshtml="
        D3dWrapperMode.D8VK ->
            "d3d8,d3d9,dxgi=n;mscoree,mshtml="
        D3dWrapperMode.CNC_DDRAW ->
            "ddraw=n,b;mscoree,mshtml="
        D3dWrapperMode.WINED3D_GL, D3dWrapperMode.AUTO ->
            "d3d9,d3d10core,d3d11,dxgi=b;mscoree,mshtml="
    }

    private fun resolveWineBackendForPe(pe: PeMetadata?): LaunchBackend = when (pe?.arch) {
        PeArchitecture.X86_32 -> LaunchBackend.WINE_BOX86
        PeArchitecture.X86_64 -> LaunchBackend.WINE_BOX64
        else -> LaunchBackend.WINE_BOX64
    }

    private fun maskHexToTasksetRange(maskHex: String): String {
        val mask = maskHex.removePrefix("0x").toLongOrNull(16) ?: 0xF0L
        val cores = (0 until 16).filter { ((mask shr it) and 1L) == 1L }
        return if (cores.isEmpty()) "4-7" else cores.joinToString(",")
    }

    private fun startWatchdog(
        game: GameEntry,
        snapshot: HardwareSnapshot,
        profile: ResolvedLaunchProfile,
        logFile: File
    ) {
        watchdogJob?.cancel()
        watchdogJob = scope.launch {
            while (isActive && activeProcess?.isAlive == true) {
                val mem = hardwareProfiler.parseMemoryProfile()
                val temp = hardwareProfiler.readSoCThermalCelsius()
                val oomWarn = mem.memAvailableMiB < snapshot.memory.oomKillGuardMiB
                _telemetry.value = TelemetrySnapshot(
                    fps = if (oomWarn) 0f else game.overrides.fpsCap.toFloat(),
                    ramUsedMiB = (mem.memTotalMiB - mem.memAvailableMiB).coerceAtLeast(0L),
                    ramTotalMiB = mem.memTotalMiB,
                    ramAvailableMiB = mem.memAvailableMiB,
                    thermalCelsius = temp,
                    activeBackendLabel = profile.chosenBackend.name,
                    activeDriverLabel = profile.chosenDriver.name,
                    cpuMaskHex = profile.cpuAffinityMaskHex,
                    oomWarning = oomWarn
                )
                if (mem.memAvailableMiB < 180L) {
                    logFile.appendText("\n[WATCHDOG] Critical low RAM (${mem.memAvailableMiB} MiB free) — trimming shader cache.\n")
                    trimOldShaderCache(File(game.rootDir, "DroidExe/shader_cache"), maxBytes = 64L * 1024 * 1024)
                }
                delay(1500L)
            }
        }
    }

    private fun teardown(reason: String) {
        _state.value = LaunchState.Stopping(reason)
        watchdogJob?.cancel()
        cleanupProcessesOnly()
        releaseContainerLock()
        releaseWakeLock()
        // Unlink transient IPC sockets
        socketDir.listFiles()?.forEach { file ->
            if (file.name.startsWith("X") || file.name.contains("pulse")) {
                runCatching { file.delete() }
            }
        }
    }

    private fun cleanupProcessesOnly() {
        if (activePid > 0) {
            NativeBridge.killProcessGroup(activePid, graceMs = 1200)
        }
        runCatching { activeProcess?.destroyForcibly() }
        runCatching { activeDisplayProcess?.destroyForcibly() }
        activeProcess = null
        activeDisplayProcess = null
        activePid = -1
    }

    private fun trimOldShaderCache(dir: File, maxBytes: Long) {
        val files = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= maxBytes) break
            total -= f.length()
            runCatching { f.delete() }
        }
    }

    private fun persistLaunchProfile(game: GameEntry, profile: ResolvedLaunchProfile) {
        runCatching {
            val out = File(game.rootDir, "DroidExe/last_launch_profile.json")
            out.parentFile?.mkdirs()
            out.writeText(json.encodeToString(profile))
        }
    }

    private fun acquireContainerLock() {
        val lockFile = File(context.cacheDir, "droidexe_container.lock")
        containerLockFile = RandomAccessFile(lockFile, "rw")
        containerLock = containerLockFile?.channel?.tryLock()
    }

    private fun releaseContainerLock() {
        runCatching { containerLock?.release() }
        runCatching { containerLockFile?.close() }
        containerLock = null
        containerLockFile = null
    }

    private fun acquireWakeLock() {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DroidExe:ContainerWakeLock").apply {
            acquire(6 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    private fun extractUnixPid(process: Process): Int {
        return runCatching {
            val field = process.javaClass.getDeclaredField("pid")
            field.isAccessible = true
            field.getInt(process)
        }.getOrDefault(-1)
    }
}
```

---

## 5. Deliverable 5 — `ComponentManager.kt`

Manages:
1. **Pre-built core runtime extraction** from `app/src/main/assets/runtimes/` (Turnip, Zink/VirGL, DXVK latest + legacy, VKD3D, D8VK, CNC DDraw, Wine Mono/Gecko/VC++, Python 2.7 & 3.x Ren'Py runtimes).
2. **GitHub Releases updater** via OkHttp querying official upstream release feeds (Turnip/AdrenoTools, DXVK, VKD3D-Proton, Box64).
3. **Unrestricted local importer** accepting `.wcp`, `.tar.xz`, `.zip`, and raw `.so` files directly from device storage (`Uri` via SAF) with **zero signature, certificate, or allowlist restrictions**. Uses canonical destination path checking strictly to avoid corrupted archive entries escaping the target component directory.

```kotlin
package com.droidexe.app.core

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.droidexe.app.model.ComponentCategory
import com.droidexe.app.model.InstalledComponent
import com.droidexe.app.model.UpstreamRelease
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

class ComponentManager(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val baseDir = File(context.filesDir, "droidexe/components").apply { mkdirs() }
    private val registryFile = File(context.filesDir, "droidexe/components_registry.json")

    private val _components = MutableStateFlow<List<InstalledComponent>>(loadRegistry())
    val components: StateFlow<List<InstalledComponent>> = _components.asStateFlow()

    private val _busyProgress = MutableStateFlow<Pair<String, Float>?>(null)
    val busyProgress: StateFlow<Pair<String, Float>?> = _busyProgress.asStateFlow()

    private val upstreamRepos = listOf(
        "K11MCH1/AdrenoToolsDrivers" to ComponentCategory.TURNIP_ICD,
        "doitsujin/dxvk" to ComponentCategory.DXVK,
        "HansKristian-Work/vkd3d-proton" to ComponentCategory.VKD3D,
        "ptitSeb/box64" to ComponentCategory.WINE_EXTRAS
    )

    fun getActiveComponent(category: ComponentCategory): InstalledComponent? =
        _components.value.firstOrNull { it.category == category && it.isActive }
            ?: _components.value.firstOrNull { it.category == category }

    fun setActiveComponent(componentId: String) {
        val current = _components.value
        val target = current.firstOrNull { it.id == componentId } ?: return
        val updated = current.map { item ->
            if (item.category == target.category) item.copy(isActive = item.id == componentId) else item
        }
        saveRegistry(updated)
    }

    fun deleteComponent(componentId: String) {
        val current = _components.value
        val target = current.firstOrNull { it.id == componentId } ?: return
        File(target.installPath).deleteRecursively()
        saveRegistry(current.filterNot { it.id == componentId })
    }

    /**
     * Extracts pre-built core runtimes packaged inside APK assets/runtimes/.
     * Safe to call repeatedly — skips already-installed IDs.
     */
    suspend fun ensureBundledRuntimesExtracted() = withContext(Dispatchers.IO) {
        val manifestText = runCatching {
            context.assets.open("runtimes/manifest.json").bufferedReader().use { it.readText() }
        }.getOrNull() ?: return@withContext

        val items = runCatching { json.parseToJsonElement(manifestText).jsonArray }.getOrNull() ?: return@withContext
        val existingIds = _components.value.map { it.id }.toSet()

        items.forEachIndexed { idx, element ->
            val obj = element.jsonObject
            val id = obj["id"]?.jsonPrimitive?.content ?: return@forEachIndexed
            if (id in existingIds) return@forEachIndexed

            val assetName = obj["file"]?.jsonPrimitive?.content ?: return@forEachIndexed
            val displayName = obj["name"]?.jsonPrimitive?.content ?: id
            val version = obj["version"]?.jsonPrimitive?.content ?: "bundled"
            val category = runCatching {
                ComponentCategory.valueOf(obj["category"]?.jsonPrimitive?.content ?: "WINE_EXTRAS")
            }.getOrDefault(ComponentCategory.WINE_EXTRAS)

            _busyProgress.value = "Extracting $displayName" to (idx.toFloat() / items.size.coerceAtLeast(1))

            val tempFile = File(context.cacheDir, "asset_$assetName")
            val extracted = runCatching {
                context.assets.open("runtimes/$assetName").use { input ->
                    FileOutputStream(tempFile).use { output -> input.copyTo(output) }
                }
                installArchiveOrBinary(
                    sourceFile = tempFile,
                    originalFileName = assetName,
                    displayName = displayName,
                    category = category,
                    version = version,
                    sourceLabel = "bundled",
                    customId = id
                )
            }
            tempFile.delete()
            extracted.onFailure { it.printStackTrace() }
        }
        _busyProgress.value = null
    }

    /**
     * Queries GitHub Releases API for latest upstream drivers and runtimes.
     */
    suspend fun fetchUpstreamReleases(): List<UpstreamRelease> = withContext(Dispatchers.IO) {
        val releases = mutableListOf<UpstreamRelease>()
        for ((repo, category) in upstreamRepos) {
            val req = Request.Builder()
                .url("https://api.github.com/repos/$repo/releases/latest")
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "DroidExe-Android/1.0")
                .build()

            runCatching {
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val body = resp.body?.string().orEmpty()
                    val obj = json.parseToJsonElement(body).jsonObject
                    val tag = obj["tag_name"]?.jsonPrimitive?.content ?: "latest"
                    val publishedAt = obj["published_at"]?.jsonPrimitive?.content ?: ""
                    val assets = obj["assets"]?.jsonArray ?: return@use
                    val match = assets.map { it.jsonObject }.firstOrNull { a ->
                        val n = a["name"]?.jsonPrimitive?.content?.lowercase(Locale.US).orEmpty()
                        n.endsWith(".zip") || n.endsWith(".tar.xz") || n.endsWith(".tar.gz") || n.endsWith(".wcp")
                    } ?: return@use
                    releases += UpstreamRelease(
                        repo = repo,
                        tagName = tag,
                        assetName = match["name"]!!.jsonPrimitive.content,
                        downloadUrl = match["browser_download_url"]!!.jsonPrimitive.content,
                        sizeBytes = match["size"]?.jsonPrimitive?.longOrNull ?: 0L,
                        category = category,
                        publishedAt = publishedAt
                    )
                }
            }
        }
        releases
    }

    /**
     * Downloads a GitHub release asset with live progress and installs it into the component store.
     */
    suspend fun downloadAndInstall(release: UpstreamRelease): Result<InstalledComponent> =
        withContext(Dispatchers.IO) {
            runCatching {
                val tempFile = File(context.cacheDir, "gh_${release.assetName}")
                val req = Request.Builder()
                    .url(release.downloadUrl)
                    .header("User-Agent", "DroidExe-Android/1.0")
                    .build()

                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code} downloading ${release.assetName}")
                    val total = resp.body?.contentLength()?.takeIf { it > 0 } ?: release.sizeBytes.coerceAtLeast(1L)
                    resp.body!!.byteStream().use { input ->
                        FileOutputStream(tempFile).use { output ->
                            val buf = ByteArray(16 * 1024)
                            var copied = 0L
                            var read: Int
                            while (input.read(buf).also { read = it } != -1) {
                                output.write(buf, 0, read)
                                copied += read
                                _busyProgress.value = "Downloading ${release.assetName}" to (copied.toFloat() / total)
                            }
                        }
                    }
                }
                val installed = installArchiveOrBinary(
                    sourceFile = tempFile,
                    originalFileName = release.assetName,
                    displayName = "${release.repo.substringAfter('/')} ${release.tagName}",
                    category = release.category,
                    version = release.tagName,
                    sourceLabel = "github"
                )
                tempFile.delete()
                _busyProgress.value = null
                installed
            }.onFailure { _busyProgress.value = null }
        }

    /**
     * Unrestricted local importer for .wcp, .tar.xz, .zip, or standalone .so drivers/runtimes.
     * Intentionally applies NO signature, developer-key, or allowlist restrictions.
     */
    suspend fun importLocalComponent(uri: Uri, categoryOverride: ComponentCategory? = null): Result<InstalledComponent> =
        withContext(Dispatchers.IO) {
            runCatching {
                val displayName = queryDisplayName(uri) ?: "custom_component_${System.currentTimeMillis()}"
                val tempFile = File(context.cacheDir, "import_${displayName.replace('/', '_')}")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(tempFile).use { output -> input.copyTo(output) }
                } ?: error("Cannot open selected URI")

                val inferredCategory = categoryOverride ?: inferCategoryFromName(displayName)
                _busyProgress.value = "Importing $displayName" to 0.5f

                val installed = installArchiveOrBinary(
                    sourceFile = tempFile,
                    originalFileName = displayName,
                    displayName = displayName.substringBeforeLast('.'),
                    category = inferredCategory,
                    version = "local-${System.currentTimeMillis() / 1000}",
                    sourceLabel = "local_import"
                )
                tempFile.delete()
                _busyProgress.value = null
                installed
            }.onFailure { _busyProgress.value = null }
        }

    private fun installArchiveOrBinary(
        sourceFile: File,
        originalFileName: String,
        displayName: String,
        category: ComponentCategory,
        version: String,
        sourceLabel: String,
        customId: String? = null
    ): InstalledComponent {
        val sha256 = computeSha256(sourceFile)
        val id = customId ?: "${category.name.lowercase(Locale.US)}_${sha256.take(10)}"
        val destDir = File(baseDir, id).apply {
            if (exists()) deleteRecursively()
            mkdirs()
        }

        val lower = originalFileName.lowercase(Locale.US)
        when {
            lower.endsWith(".tar.xz") || lower.endsWith(".wcp") && isXzStream(sourceFile) ->
                extractTarXz(sourceFile, destDir)
            lower.endsWith(".zip") || lower.endsWith(".wcp") ->
                extractZip(sourceFile, destDir)
            lower.endsWith(".so") -> {
                val outSo = File(destDir, originalFileName)
                sourceFile.copyTo(outSo, overwrite = true)
                NativeBridge.chmodExec(outSo.absolutePath)
                generateTurnipIcdJsonIfNeeded(destDir, outSo)
            }
            else -> {
                // Unknown extension: store directly without rejecting user's sideloaded file
                val rawOut = File(destDir, originalFileName)
                sourceFile.copyTo(rawOut, overwrite = true)
                NativeBridge.chmodExec(rawOut.absolutePath)
            }
        }

        // Auto-generate Vulkan ICD manifest if an extracted .so looks like Turnip/Freedreno
        destDir.walkTopDown().firstOrNull {
            it.isFile && it.name.contains("freedreno", ignoreCase = true) && it.extension == "so"
        }?.let { generateTurnipIcdJsonIfNeeded(destDir, it) }

        val shouldActivate = getActiveComponent(category) == null || sourceLabel == "local_import"
        val installed = InstalledComponent(
            id = id,
            name = displayName,
            category = category,
            version = version,
            installPath = destDir.absolutePath,
            source = sourceLabel,
            sizeBytes = sourceFile.length(),
            sha256 = sha256,
            isActive = shouldActivate
        )

        val nextList = _components.value.map {
            if (shouldActivate && it.category == category) it.copy(isActive = false) else it
        }.filterNot { it.id == id } + installed
        saveRegistry(nextList)
        return installed
    }

    private fun extractZip(zipFile: File, destDir: File) {
        val canonicalRoot = destDir.canonicalPath
        ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val outFile = File(destDir, entry.name)
                if (outFile.canonicalPath.startsWith(canonicalRoot + File.separator)) {
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { zis.copyTo(it) }
                        if (outFile.extension == "so" || outFile.parentFile?.name == "bin") {
                            NativeBridge.chmodExec(outFile.absolutePath)
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    private fun extractTarXz(archiveFile: File, destDir: File) {
        val canonicalRoot = destDir.canonicalPath
        TarArchiveInputStream(
            XZCompressorInputStream(BufferedInputStream(FileInputStream(archiveFile)))
        ).use { tis ->
            var entry = tis.nextTarEntry
            while (entry != null) {
                val outFile = File(destDir, entry.name)
                if (outFile.canonicalPath.startsWith(canonicalRoot + File.separator)) {
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else if (entry.isSymbolicLink && entry.linkName.isNotBlank()) {
                        outFile.parentFile?.mkdirs()
                        NativeBridge.createSymlink(entry.linkName, outFile.absolutePath)
                    } else {
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { tis.copyTo(it) }
                        if ((entry.mode and 0b001000000) != 0 || outFile.extension == "so") {
                            NativeBridge.chmodExec(outFile.absolutePath)
                        }
                    }
                }
                entry = tis.nextTarEntry
            }
        }
    }

    private fun generateTurnipIcdJsonIfNeeded(destDir: File, soFile: File) {
        val icdFile = File(destDir, "freedreno_icd.aarch64.json")
        if (icdFile.exists()) return
        icdFile.writeText(
            """
            {
              "file_format_version": "1.0.0",
              "ICD": {
                "library_path": "${soFile.absolutePath}",
                "api_version": "1.3.296"
              }
            }
            """.trimIndent()
        )
    }

    private fun isXzStream(file: File): Boolean = runCatching {
        FileInputStream(file).use { input ->
            val magic = ByteArray(6)
            input.read(magic) == 6 &&
                magic[0] == 0xFD.toByte() && magic[1] == '7'.code.toByte() &&
                magic[2] == 'z'.code.toByte() && magic[3] == 'X'.code.toByte() &&
                magic[4] == 'Z'.code.toByte() && magic[5] == 0x00.toByte()
        }
    }.getOrDefault(false)

    private fun inferCategoryFromName(name: String): ComponentCategory {
        val n = name.lowercase(Locale.US)
        return when {
            "turnip" in n || "freedreno" in n || "adreno" in n -> ComponentCategory.TURNIP_ICD
            "vkd3d" in n -> ComponentCategory.VKD3D
            "dxvk" in n -> ComponentCategory.DXVK
            "d8vk" in n || "ddraw" in n -> ComponentCategory.D8VK_DDRAW
            "zink" in n || "virgl" in n -> ComponentCategory.ZINK_VIRGL
            "py2" in n || "renpy7" in n -> ComponentCategory.RENPY_PY2
            "py3" in n || "renpy8" in n -> ComponentCategory.RENPY_PY3
            "rootfs" in n -> ComponentCategory.ROOTFS
            n.endsWith(".so") -> ComponentCategory.CUSTOM_SO
            else -> ComponentCategory.WINE_EXTRAS
        }
    }

    private fun computeSha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        DigestInputStream(FileInputStream(file), md).use { dis ->
            val buf = ByteArray(16 * 1024)
            while (dis.read(buf) != -1) { /* digest stream */ }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    private fun loadRegistry(): List<InstalledComponent> {
        if (!registryFile.isFile) return emptyList()
        return runCatching {
            json.decodeFromString<List<InstalledComponent>>(registryFile.readText())
        }.getOrDefault(emptyList())
    }

    private fun saveRegistry(list: List<InstalledComponent>) {
        _components.value = list
        runCatching {
            registryFile.parentFile?.mkdirs()
            registryFile.writeText(json.encodeToString(list))
        }
    }
}
```

---

## 6. Deliverable 6 — Jetpack Compose UI (GameHub-Inspired, AMOLED)

### 6.1 `ui/theme/Theme.kt`

```kotlin
package com.droidexe.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droidexe.app.model.ThemeMode

// AMOLED Dark Tokens (Default)
val AmoledBlack = Color(0xFF000000)
val AmoledCard = Color(0xFF0D1110)
val AmoledCardElevated = Color(0xFF141B19)
val NeonMint = Color(0xFF42FFB0)
val NeonMintDim = Color(0xFF1E9B68)
val DarkTextPrimary = Color(0xFFECF7F2)
val DarkTextSecondary = Color(0xFF8AA399)
val DarkOutline = Color(0xFF1F2D28)

// Light Tokens
val LightBackground = Color(0xFFF5F8F6)
val LightCard = Color(0xFFFFFFFF)
val LightCardElevated = Color(0xFFEAF2EE)
val DeepMint = Color(0xFF008F65)
val LightTextPrimary = Color(0xFF0A1612)
val LightTextSecondary = Color(0xFF4E665D)
val LightOutline = Color(0xFFD2E0DA)

val AlertCoral = Color(0xFFFF5A5F)
val WarnAmber = Color(0xFFFFB547)

private val DroidExeDarkColorScheme = darkColorScheme(
    primary = NeonMint,
    onPrimary = AmoledBlack,
    primaryContainer = Color(0xFF0E3828),
    onPrimaryContainer = NeonMint,
    secondary = Color(0xFF6CE6FF),
    onSecondary = AmoledBlack,
    background = AmoledBlack,
    onBackground = DarkTextPrimary,
    surface = AmoledBlack,
    onSurface = DarkTextPrimary,
    surfaceVariant = AmoledCard,
    onSurfaceVariant = DarkTextSecondary,
    surfaceContainerLow = AmoledCard,
    surfaceContainer = AmoledCardElevated,
    outline = DarkOutline,
    error = AlertCoral,
    onError = Color.White
)

private val DroidExeLightColorScheme = lightColorScheme(
    primary = DeepMint,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD3F4E7),
    onPrimaryContainer = Color(0xFF003B28),
    secondary = Color(0xFF006D82),
    onSecondary = Color.White,
    background = LightBackground,
    onBackground = LightTextPrimary,
    surface = LightBackground,
    onSurface = LightTextPrimary,
    surfaceVariant = LightCard,
    onSurfaceVariant = LightTextSecondary,
    surfaceContainerLow = LightCard,
    surfaceContainer = LightCardElevated,
    outline = LightOutline,
    error = Color(0xFFBA1A1A),
    onError = Color.White
)

val DroidExeTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Black,
        fontSize = 30.sp,
        letterSpacing = (-0.5).sp
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        letterSpacing = 0.4.sp
    )
)

val DroidExeShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp)
)

@Composable
fun DroidExeTheme(
    themeMode: ThemeMode = ThemeMode.DARK_AMOLED,
    content: @Composable () -> Unit
) {
    val useDark = when (themeMode) {
        ThemeMode.DARK_AMOLED -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM_DEFAULT -> isSystemInDarkTheme()
    }
    MaterialTheme(
        colorScheme = if (useDark) DroidExeDarkColorScheme else DroidExeLightColorScheme,
        typography = DroidExeTypography,
        shapes = DroidExeShapes,
        content = content
    )
}
```

### 6.2 `ui/MainScreen.kt`

Supports **dual orientation**:
- **Portrait:** AMOLED library grid + quick tools strip (Scan, Drivers, Vulkan Report, Theme switcher, Hardware telemetry pill).
- **Landscape:** GameHub-style horizontal cover-flow carousel with **D-pad / controller focus navigation** (`onPreviewKeyEvent`), crisp active focus border, centered hero title banner, and instant hero `PLAY` button.

```kotlin
package com.droidexe.app.ui

import android.content.res.Configuration
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.droidexe.app.model.*
import kotlinx.coroutines.launch

@Composable
fun MainScreen(
    games: List<GameEntry>,
    hardware: HardwareSnapshot?,
    themeMode: ThemeMode,
    hasStoragePermission: Boolean,
    isScanning: Boolean,
    onRequestStoragePermission: () -> Unit,
    onCycleTheme: () -> Unit,
    onRescanLibrary: () -> Unit,
    onOpenComponents: () -> Unit,
    onImportVulkanReport: () -> Unit,
    onSelectGame: (GameEntry) -> Unit,
    onLaunchGame: (GameEntry) -> Unit
) {
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            DroidExeTopBar(
                hardware = hardware,
                themeMode = themeMode,
                isScanning = isScanning,
                onCycleTheme = onCycleTheme,
                onRescan = onRescanLibrary,
                onOpenComponents = onOpenComponents,
                onImportVulkanReport = onImportVulkanReport
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (!hasStoragePermission) {
                StoragePermissionBanner(onGrantClick = onRequestStoragePermission)
            }

            if (games.isEmpty()) {
                EmptyLibraryState(
                    isScanning = isScanning,
                    onRescan = onRescanLibrary,
                    onOpenComponents = onOpenComponents
                )
            } else if (isLandscape) {
                GameHubLandscapeCarousel(
                    games = games,
                    hardware = hardware,
                    onSelectGame = onSelectGame,
                    onLaunchGame = onLaunchGame
                )
            } else {
                PortraitLibraryGrid(
                    games = games,
                    onSelectGame = onSelectGame,
                    onLaunchGame = onLaunchGame,
                    onOpenComponents = onOpenComponents,
                    onImportVulkanReport = onImportVulkanReport,
                    onRescan = onRescanLibrary
                )
            }
        }
    }
}

@Composable
private fun DroidExeTopBar(
    hardware: HardwareSnapshot?,
    themeMode: ThemeMode,
    isScanning: Boolean,
    onCycleTheme: () -> Unit,
    onRescan: () -> Unit,
    onOpenComponents: () -> Unit,
    onImportVulkanReport: () -> Unit
) {
    val themeIcon = when (themeMode) {
        ThemeMode.DARK_AMOLED -> Icons.Rounded.DarkMode
        ThemeMode.LIGHT -> Icons.Rounded.LightMode
        ThemeMode.SYSTEM_DEFAULT -> Icons.Rounded.BrightnessAuto
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "DROID",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "EXE",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(10.dp))
                hardware?.let { hw ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {
                        Text(
                            text = "${hw.cpu.recommendedPerformanceMaskHex} · ${hw.memory.memAvailableMiB}MB",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }
            hardware?.let { hw ->
                Text(
                    text = "${hw.vulkan.deviceName} · VK ${hw.vulkan.apiVersion}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(
                onClick = onImportVulkanReport,
                modifier = Modifier.testTag("import_vulkan_button")
            ) {
                Icon(Icons.Outlined.Memory, contentDescription = "Import vulkan_report.json")
            }
            IconButton(
                onClick = onOpenComponents,
                modifier = Modifier.testTag("component_manager_button")
            ) {
                Icon(Icons.Outlined.Extension, contentDescription = "Component Manager")
            }
            IconButton(
                onClick = onRescan,
                modifier = Modifier.testTag("rescan_library_button")
            ) {
                if (isScanning) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Rescan library")
                }
            }
            IconButton(
                onClick = onCycleTheme,
                modifier = Modifier.testTag("theme_switcher_button")
            ) {
                Icon(themeIcon, contentDescription = "Switch theme ($themeMode)")
            }
        }
    }
}

@Composable
private fun PortraitLibraryGrid(
    games: List<GameEntry>,
    onSelectGame: (GameEntry) -> Unit,
    onLaunchGame: (GameEntry) -> Unit,
    onOpenComponents: () -> Unit,
    onImportVulkanReport: () -> Unit,
    onRescan: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        // Quick tools strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            QuickToolPill("Scan", Icons.Rounded.FolderOpen, Modifier.weight(1f), onRescan)
            QuickToolPill("Drivers", Icons.Rounded.Tune, Modifier.weight(1f), onOpenComponents)
            QuickToolPill("VK JSON", Icons.Rounded.DataObject, Modifier.weight(1f), onImportVulkanReport)
        }

        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 156.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            items(games, key = { it.id }) { game ->
                PortraitGameCard(
                    game = game,
                    onClick = { onSelectGame(game) },
                    onPlayClick = { onLaunchGame(game) }
                )
            }
        }
    }
}

@Composable
private fun PortraitGameCard(
    game: GameEntry,
    onClick: () -> Unit,
    onPlayClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .testTag("game_card_${game.id}"),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 10f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(
                                MaterialTheme.colorScheme.primaryContainer,
                                MaterialTheme.colorScheme.surfaceContainer
                            )
                        )
                    )
            ) {
                EngineBadge(
                    engine = game.engine,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                )
                if (game.hasWindowsNativeBlockers) {
                    Icon(
                        imageVector = Icons.Rounded.SwapHoriz,
                        contentDescription = "Wine fallback flagged",
                        tint = Color(0xFFFFB547),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                            .size(18.dp)
                    )
                }
                Icon(
                    imageVector = engineIcon(game.engine),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.65f),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(36.dp)
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = game.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = "${game.overrides.width}×${game.overrides.height} · ${if (game.provisioned) "Ready" else "Pending"}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = onPlayClick,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("play_button_${game.id}"),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("PLAY", fontWeight = FontWeight.Bold)
            }
        }
    }
}

/**
 * GameHub-style Landscape Horizontal Cover-Flow Carousel with D-pad & Gamepad Focus Navigation.
 */
@Composable
private fun GameHubLandscapeCarousel(
    games: List<GameEntry>,
    hardware: HardwareSnapshot?,
    onSelectGame: (GameEntry) -> Unit,
    onLaunchGame: (GameEntry) -> Unit
) {
    var selectedIndex by remember(games.size) { mutableIntStateOf(0) }
    val clampedIndex = selectedIndex.coerceIn(0, (games.size - 1).coerceAtLeast(0))
    val activeGame = games[clampedIndex]
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val rootFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) { rootFocus.requestFocus() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .focusRequester(rootFocus)
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.DirectionRight, Key.ButtonR1 -> {
                        if (clampedIndex < games.lastIndex) {
                            selectedIndex = clampedIndex + 1
                            coroutineScope.launch { listState.animateScrollToItem(selectedIndex) }
                        }
                        true
                    }
                    Key.DirectionLeft, Key.ButtonL1 -> {
                        if (clampedIndex > 0) {
                            selectedIndex = clampedIndex - 1
                            coroutineScope.launch { listState.animateScrollToItem(selectedIndex) }
                        }
                        true
                    }
                    Key.Enter, Key.DirectionCenter, Key.ButtonA -> {
                        onLaunchGame(activeGame)
                        true
                    }
                    Key.ButtonX, Key.ButtonY -> {
                        onSelectGame(activeGame)
                        true
                    }
                    else -> false
                }
            }
            .padding(horizontal = 24.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        // Hero Info Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                EngineBadge(engine = activeGame.engine)
                Spacer(Modifier.height(8.dp))
                Text(
                    text = activeGame.title,
                    style = MaterialTheme.typography.displaySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = buildString {
                        append("${activeGame.overrides.width}×${activeGame.overrides.height} @ ${activeGame.overrides.fpsCap} FPS")
                        hardware?.let { append("  ·  Cores ${it.cpu.recommendedPerformanceMaskHex}") }
                        if (activeGame.hasWindowsNativeBlockers) append("  ·  Auto Wine Fallback")
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(
                    onClick = { onSelectGame(activeGame) },
                    modifier = Modifier
                        .heightIn(min = 52.dp)
                        .testTag("hero_profile_button"),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Icon(Icons.Outlined.Tune, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("PROFILE")
                }
                Button(
                    onClick = { onLaunchGame(activeGame) },
                    modifier = Modifier
                        .heightIn(min = 52.dp)
                        .widthIn(min = 148.dp)
                        .testTag("hero_play_button"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("PLAY", fontWeight = FontWeight.Black)
                }
            }
        }

        // Cover-flow Carousel
        LazyRow(
            state = listState,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(vertical = 12.dp, horizontal = 4.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            itemsIndexed(games, key = { _, g -> g.id }) { idx, game ->
                val isSelected = idx == clampedIndex
                val scale by animateFloatAsState(if (isSelected) 1.06f else 0.94f, label = "cardScale")
                val borderColor by animateColorAsState(
                    if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                    label = "cardBorder"
                )
                Surface(
                    modifier = Modifier
                        .width(220.dp)
                        .height(132.dp)
                        .scale(scale)
                        .border(if (isSelected) 2.dp else 1.dp, borderColor, MaterialTheme.shapes.medium)
                        .clickable {
                            if (isSelected) onLaunchGame(game) else selectedIndex = idx
                        }
                        .testTag("carousel_card_${game.id}"),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.medium
                ) {
                    Box(modifier = Modifier.fillMaxSize().padding(14.dp)) {
                        Icon(
                            imageVector = engineIcon(game.engine),
                            contentDescription = null,
                            tint = if (isSelected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .size(28.dp)
                        )
                        Column(modifier = Modifier.align(Alignment.BottomStart)) {
                            Text(
                                text = game.title,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = game.engine.name.replace('_', ' '),
                                style = MaterialTheme.typography.labelMedium,
                                color = if (isSelected) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EngineBadge(engine: EngineType, modifier: Modifier = Modifier) {
    val label = when (engine) {
        EngineType.UNITY_IL2CPP -> "UNITY IL2CPP"
        EngineType.UNITY_MONO -> "UNITY MONO"
        EngineType.RENPY_PY2 -> "REN'PY PY2"
        EngineType.RENPY_PY3 -> "REN'PY PY3"
        EngineType.WIN64_EXE -> "WIN64"
        EngineType.WIN32_EXE -> "WIN32"
        EngineType.UNKNOWN -> "EXE"
    }
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.background.copy(alpha = 0.85f),
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f))
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun QuickToolPill(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

@Composable
private fun StoragePermissionBanner(onGrantClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        shape = MaterialTheme.shapes.medium
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(Icons.Rounded.FolderSpecial, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
            Column(modifier = Modifier.weight(1f)) {
                Text("All-Files Access Required", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Needed for auto-provisioning saves, symlinks, and scanning /DroidExe.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Button(
                onClick = onGrantClick,
                modifier = Modifier.heightIn(min = 48.dp).testTag("grant_storage_button")
            ) {
                Text("GRANT")
            }
        }
    }
}

@Composable
private fun EmptyLibraryState(
    isScanning: Boolean,
    onRescan: () -> Unit,
    onOpenComponents: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(84.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Rounded.SportsEsports,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(44.dp)
            )
        }
        Spacer(Modifier.height(16.dp))
        Text("No Titles Found", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(6.dp))
        Text(
            "Place Windows .exe, Unity, or Ren'Py folders inside /storage/emulated/0/DroidExe/Games and rescan.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = onRescan,
                enabled = !isScanning,
                modifier = Modifier.heightIn(min = 48.dp)
            ) { Text(if (isScanning) "SCANNING..." else "SCAN LIBRARY") }
            OutlinedButton(
                onClick = onOpenComponents,
                modifier = Modifier.heightIn(min = 48.dp)
            ) { Text("DRIVERS") }
        }
    }
}

private fun engineIcon(engine: EngineType) = when (engine) {
    EngineType.UNITY_MONO, EngineType.UNITY_IL2CPP -> Icons.Rounded.ViewInAr
    EngineType.RENPY_PY2, EngineType.RENPY_PY3 -> Icons.Rounded.MenuBook
    EngineType.WIN64_EXE, EngineType.WIN32_EXE, EngineType.UNKNOWN -> Icons.Rounded.DesktopWindows
}
```

### 6.3 `ui/GameDetailSheet.kt`

```kotlin
package com.droidexe.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.droidexe.app.model.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GameDetailSheet(
    game: GameEntry,
    resolvedProfile: ResolvedLaunchProfile?,
    onDismiss: () -> Unit,
    onUpdateOverrides: (GameEntry) -> Unit,
    onProvisionFolders: (GameEntry) -> Unit,
    onLaunchDirect: (GameEntry) -> Unit,
    onLaunchWineFallback: (GameEntry) -> Unit
) {
    var draft by remember(game) { mutableStateOf(game.overrides) }
    var showEnvJson by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
        dragHandle = { BottomSheetDefaults.DragHandle() }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(game.title, style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "${game.engine.name} · ${game.peMetadata?.arch?.name ?: game.renpyVersion ?: "N/A"}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                FilledTonalIconButton(
                    onClick = { onProvisionFolders(game) },
                    modifier = Modifier.testTag("provision_folders_button")
                ) {
                    Icon(Icons.Rounded.CreateNewFolder, contentDescription = "Auto-provision folders")
                }
            }

            if (game.hasWindowsNativeBlockers) {
                Surface(
                    color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f))
                ) {
                    Text(
                        "Native Windows blockers detected (${game.blockerFiles.joinToString(", ").take(90)}). Auto-routing to Wine direct launch.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            // Backend Selector
            OptionRow(
                title = "Execution Backend",
                options = LaunchBackend.entries,
                selected = draft.backend,
                label = { it.name.replace('_', ' ') },
                onSelect = { draft = draft.copy(backend = it); onUpdateOverrides(game.copy(overrides = draft)) }
            )

            // Driver Selector
            OptionRow(
                title = "Graphics Driver / ICD",
                options = GraphicsDriverMode.entries,
                selected = draft.driverMode,
                label = { it.name.replace('_', ' ') },
                onSelect = { draft = draft.copy(driverMode = it); onUpdateOverrides(game.copy(overrides = draft)) }
            )

            // D3D Wrapper
            OptionRow(
                title = "D3D → Vulkan Wrapper",
                options = D3dWrapperMode.entries,
                selected = draft.d3dWrapper,
                label = { it.name.replace('_', ' ') },
                onSelect = { draft = draft.copy(d3dWrapper = it); onUpdateOverrides(game.copy(overrides = draft)) }
            )

            // Box64 Preset
            OptionRow(
                title = "Box64 Dynarec Preset",
                options = Box64Preset.entries,
                selected = draft.box64Preset,
                label = { it.name.replace('_', ' ') },
                onSelect = { draft = draft.copy(box64Preset = it); onUpdateOverrides(game.copy(overrides = draft)) }
            )

            // Resolution quick chips
            val resolutions = listOf(960 to 540, 1280 to 720, 1600 to 900, 1920 to 1080)
            OptionRow(
                title = "Render Resolution",
                options = resolutions,
                selected = draft.width to draft.height,
                label = { "${it.first}×${it.second}" },
                onSelect = { (w, h) ->
                    draft = draft.copy(width = w, height = h)
                    onUpdateOverrides(game.copy(overrides = draft))
                }
            )

            // Desktop Shell Toggle (Off = GameHub direct launch)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Boot Windows Desktop Shell", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Off = GameHub instant fullscreen direct launch",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = draft.enableDesktopShell,
                    onCheckedChange = {
                        draft = draft.copy(enableDesktopShell = it)
                        onUpdateOverrides(game.copy(overrides = draft))
                    }
                )
            }

            // Custom Launch Args
            OutlinedTextField(
                value = draft.customArgs,
                onValueChange = {
                    draft = draft.copy(customArgs = it)
                    onUpdateOverrides(game.copy(overrides = draft))
                },
                label = { Text("Extra Launch Arguments") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            // Resolved Launch Env Preview
            TextButton(onClick = { showEnvJson = !showEnvJson }) {
                Icon(if (showEnvJson) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = null)
                Spacer(Modifier.width(4.dp))
                Text(if (showEnvJson) "Hide Resolved Environment" else "Inspect Resolved Environment")
            }

            if (showEnvJson && resolvedProfile != null) {
                Surface(
                    color = MaterialTheme.colorScheme.background,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            "CPU Mask: ${resolvedProfile.cpuAffinityMaskHex} · Backend: ${resolvedProfile.chosenBackend}",
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            "WINEDLLOVERRIDES=${resolvedProfile.wineDllOverrides}",
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.labelMedium
                        )
                        resolvedProfile.warnings.forEach { w ->
                            Text("⚠ $w", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }

            // Primary Launch Actions
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (game.engine == EngineType.RENPY_PY2 || game.engine == EngineType.RENPY_PY3) {
                    OutlinedButton(
                        onClick = { onLaunchWineFallback(game.copy(overrides = draft)) },
                        modifier = Modifier.weight(1f).heightIn(min = 50.dp).testTag("launch_wine_fallback_button")
                    ) { Text("WINE FALLBACK") }
                }
                Button(
                    onClick = { onLaunchDirect(game.copy(overrides = draft)) },
                    modifier = Modifier.weight(1f).heightIn(min = 50.dp).testTag("sheet_play_button")
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("LAUNCH", fontWeight = FontWeight.Black)
                }
            }
        }
    }
}

@Composable
private fun <T> OptionRow(
    title: String,
    options: List<T>,
    selected: T,
    label: (T) -> String,
    onSelect: (T) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            options.forEach { opt ->
                FilterChip(
                    selected = opt == selected,
                    onClick = { onSelect(opt) },
                    label = { Text(label(opt), style = MaterialTheme.typography.labelMedium) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }
    }
}
```

### 6.4 `ui/OverlayControls.kt`

Fullscreen runtime HUD & input layer attached above the X11/Ren'Py `SurfaceView`:
- Top telemetry strip (FPS, RAM used/free, SoC °C, CPU mask, OOM warning badge).
- Virtual Gamepad (D-pad, ABXY face cluster, L1/R1/L2/R2, Start/Select).
- Trackpad pointer mode with drag-to-move + L/R click buttons.
- Compact virtual keyboard drawer (`ESC`, `TAB`, `SPACE`, `ENTER`, `SHIFT`, `CTRL`, `ALT`, `F1–F5`).
- Quick menu toggle (Hide Controls, Trackpad Mode, Keyboard, Force Kill).

```kotlin
package com.droidexe.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.droidexe.app.model.TelemetrySnapshot

enum class OverlayInputMode { GAMEPAD, TRACKPAD, HIDDEN }

@Composable
fun OverlayControls(
    telemetry: TelemetrySnapshot,
    onVirtualKey: (keyName: String, isDown: Boolean) -> Unit,
    onTrackpadDelta: (dx: Float, dy: Float) -> Unit,
    onMouseButton: (button: Int, isDown: Boolean) -> Unit,
    onExitSession: () -> Unit,
    modifier: Modifier = Modifier
) {
    var inputMode by remember { mutableStateOf(OverlayInputMode.GAMEPAD) }
    var showKeyboard by remember { mutableStateOf(false) }
    var showHud by remember { mutableStateOf(true) }

    Box(modifier = modifier.fillMaxSize()) {
        // Trackpad full-screen gesture layer when enabled
        if (inputMode == OverlayInputMode.TRACKPAD) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectDragGestures { change, dragAmount ->
                            change.consume()
                            onTrackpadDelta(dragAmount.x, dragAmount.y)
                        }
                    }
            )
        }

        // Top-left live telemetry HUD pill
        if (showHud) {
            Surface(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(12.dp),
                color = Color.Black.copy(alpha = 0.62f),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(
                    1.dp,
                    if (telemetry.oomWarning) Color(0xFFFF5A5F) else MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                )
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${telemetry.fps.toInt()} FPS",
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "RAM ${telemetry.ramUsedMiB}/${telemetry.ramTotalMiB}M",
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (telemetry.oomWarning) Color(0xFFFF5A5F) else Color.White
                    )
                    Text(
                        text = "${telemetry.thermalCelsius.toInt()}°C",
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White
                    )
                    Text(
                        text = telemetry.cpuMaskHex,
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.labelMedium,
                        color = Color(0xFF9AC2B3)
                    )
                }
            }
        }

        // Top-right quick utility bar
        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            OverlayIconAction(Icons.Rounded.Analytics, "Toggle HUD") { showHud = !showHud }
            OverlayIconAction(
                if (inputMode == OverlayInputMode.TRACKPAD) Icons.Rounded.Mouse else Icons.Rounded.SportsEsports,
                "Switch Gamepad/Trackpad"
            ) {
                inputMode = when (inputMode) {
                    OverlayInputMode.GAMEPAD -> OverlayInputMode.TRACKPAD
                    OverlayInputMode.TRACKPAD -> OverlayInputMode.HIDDEN
                    OverlayInputMode.HIDDEN -> OverlayInputMode.GAMEPAD
                }
            }
            OverlayIconAction(Icons.Rounded.Keyboard, "Toggle Keyboard") { showKeyboard = !showKeyboard }
            OverlayIconAction(
                Icons.Rounded.Close,
                "Force Exit",
                tint = Color(0xFFFF5A5F),
                tag = "overlay_exit_button",
                onClick = onExitSession
            )
        }

        // Gamepad cluster
        if (inputMode == OverlayInputMode.GAMEPAD && !showKeyboard) {
            // Left: D-Pad
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 24.dp, bottom = 24.dp)
                    .size(148.dp)
            ) {
                PadButton("▲", Modifier.align(Alignment.TopCenter)) { down -> onVirtualKey("UP", down) }
                PadButton("▼", Modifier.align(Alignment.BottomCenter)) { down -> onVirtualKey("DOWN", down) }
                PadButton("◀", Modifier.align(Alignment.CenterStart)) { down -> onVirtualKey("LEFT", down) }
                PadButton("▶", Modifier.align(Alignment.CenterEnd)) { down -> onVirtualKey("RIGHT", down) }
            }

            // Right: ABXY Face Buttons
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 24.dp, bottom = 24.dp)
                    .size(148.dp)
            ) {
                PadButton("Y", Modifier.align(Alignment.TopCenter)) { down -> onVirtualKey("Y", down) }
                PadButton("A", Modifier.align(Alignment.BottomCenter), accent = true) { down -> onVirtualKey("ENTER", down) }
                PadButton("X", Modifier.align(Alignment.CenterStart)) { down -> onVirtualKey("X", down) }
                PadButton("B", Modifier.align(Alignment.CenterEnd)) { down -> onVirtualKey("ESC", down) }
            }

            // Bottom center: Select / Start
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                MiniKeyPill("SELECT") { onVirtualKey("TAB", true); onVirtualKey("TAB", false) }
                MiniKeyPill("START") { onVirtualKey("ENTER", true); onVirtualKey("ENTER", false) }
            }
        }

        // Trackpad L/R Click Buttons
        if (inputMode == OverlayInputMode.TRACKPAD && !showKeyboard) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Button(
                    onClick = { onMouseButton(1, true); onMouseButton(1, false) },
                    modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 120.dp)
                ) { Text("LEFT CLICK") }
                OutlinedButton(
                    onClick = { onMouseButton(3, true); onMouseButton(3, false) },
                    modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 120.dp)
                ) { Text("RIGHT CLICK", color = Color.White) }
            }
        }

        // Compact Virtual Keyboard Drawer
        if (showKeyboard) {
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(12.dp),
                color = Color.Black.copy(alpha = 0.88f),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    val row1 = listOf("ESC", "F1", "F2", "F3", "F4", "F5", "TAB", "SPACE")
                    val row2 = listOf("CTRL", "ALT", "SHIFT", "ENTER", "BKSP", "UP", "DOWN", "LEFT", "RIGHT")
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row1.forEach { k -> MiniKeyPill(k) { onVirtualKey(k, true); onVirtualKey(k, false) } }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row2.forEach { k -> MiniKeyPill(k) { onVirtualKey(k, true); onVirtualKey(k, false) } }
                    }
                }
            }
        }
    }
}

@Composable
private fun OverlayIconAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    tint: Color = Color.White,
    tag: String = "",
    onClick: () -> Unit
) {
    Surface(
        color = Color.Black.copy(alpha = 0.55f),
        shape = CircleShape,
        modifier = if (tag.isNotEmpty()) Modifier.testTag(tag) else Modifier
    ) {
        IconButton(onClick = onClick) {
            Icon(icon, contentDescription = description, tint = tint)
        }
    }
}

@Composable
private fun PadButton(
    label: String,
    modifier: Modifier = Modifier,
    accent: Boolean = false,
    onEvent: (Boolean) -> Unit
) {
    Surface(
        modifier = modifier.size(52.dp),
        color = if (accent) MaterialTheme.colorScheme.primary.copy(alpha = 0.30f)
        else Color.Black.copy(alpha = 0.45f),
        shape = CircleShape,
        border = BorderStroke(
            1.dp,
            if (accent) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.32f)
        ),
        onClick = { onEvent(true); onEvent(false) }
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(label, color = Color.White, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun MiniKeyPill(label: String, onClick: () -> Unit) {
    Surface(
        color = Color.White.copy(alpha = 0.14f),
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
        modifier = Modifier.heightIn(min = 48.dp),
        onClick = onClick
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 10.dp)
        ) {
            Text(label, color = Color.White, style = MaterialTheme.typography.labelMedium)
        }
    }
}
```

### 6.5 Glue Layer (`ComponentManagerSheet.kt`, `DroidExeViewModel.kt`, `MainActivity.kt`, `RuntimeActivity.kt`)

```kotlin
// ui/ComponentManagerSheet.kt
package com.droidexe.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.droidexe.app.model.InstalledComponent
import com.droidexe.app.model.UpstreamRelease

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ComponentManagerSheet(
    installed: List<InstalledComponent>,
    releases: List<UpstreamRelease>,
    busyProgress: Pair<String, Float>?,
    onDismiss: () -> Unit,
    onFetchUpdates: () -> Unit,
    onInstallRelease: (UpstreamRelease) -> Unit,
    onImportLocal: () -> Unit,
    onSetActive: (String) -> Unit,
    onDelete: (String) -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceVariant) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Component Manager", style = MaterialTheme.typography.headlineSmall)
                Row {
                    FilledTonalButton(
                        onClick = onImportLocal,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("import_local_component_button")
                    ) {
                        Icon(Icons.Rounded.FileUpload, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text("IMPORT")
                    }
                    Spacer(Modifier.width(6.dp))
                    IconButton(onClick = onFetchUpdates, modifier = Modifier.testTag("fetch_github_updates_button")) {
                        Icon(Icons.Rounded.CloudSync, contentDescription = "Fetch GitHub releases")
                    }
                }
            }

            busyProgress?.let { (label, progress) ->
                Column {
                    Text(label, style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                }
            }

            LazyColumn(
                modifier = Modifier.heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (releases.isNotEmpty()) {
                    item { Text("Upstream GitHub Releases", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary) }
                    items(releases, key = { "${it.repo}_${it.tagName}" }) { rel ->
                        ListItem(
                            headlineContent = { Text("${rel.repo.substringAfter('/')} ${rel.tagName}") },
                            supportingContent = { Text(rel.assetName) },
                            trailingContent = {
                                TextButton(onClick = { onInstallRelease(rel) }) { Text("INSTALL") }
                            }
                        )
                    }
                }
                item { Text("Installed Drivers & Runtimes (${installed.size})", style = MaterialTheme.typography.titleSmall) }
                items(installed, key = { it.id }) { item ->
                    ListItem(
                        headlineContent = { Text(item.name) },
                        supportingContent = { Text("${item.category.name} · ${item.source} · ${item.version}") },
                        leadingContent = {
                            RadioButton(selected = item.isActive, onClick = { onSetActive(item.id) })
                        },
                        trailingContent = {
                            IconButton(onClick = { onDelete(item.id) }) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete ${item.name}")
                            }
                        }
                    )
                }
            }
        }
    }
}
```

```kotlin
// ui/DroidExeViewModel.kt
package com.droidexe.app.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.droidexe.app.core.*
import com.droidexe.app.model.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.io.File

class DroidExeViewModel(app: Application) : AndroidViewModel(app) {
    val hardwareProfiler = HardwareProfiler(app)
    val gameScanner = GameScanner(app)
    val componentManager = ComponentManager(app)
    val orchestrator = LaunchOrchestrator(app, hardwareProfiler, gameScanner, componentManager)

    private val _themeMode = MutableStateFlow(ThemeMode.DARK_AMOLED)
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    private val _games = MutableStateFlow<List<GameEntry>>(emptyList())
    val games: StateFlow<List<GameEntry>> = _games.asStateFlow()

    private val _hardware = MutableStateFlow<HardwareSnapshot?>(null)
    val hardware: StateFlow<HardwareSnapshot?> = _hardware.asStateFlow()

    private val _releases = MutableStateFlow<List<UpstreamRelease>>(emptyList())
    val releases: StateFlow<List<UpstreamRelease>> = _releases.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _selectedProfilePreview = MutableStateFlow<ResolvedLaunchProfile?>(null)
    val selectedProfilePreview: StateFlow<ResolvedLaunchProfile?> = _selectedProfilePreview.asStateFlow()

    init {
        viewModelScope.launch {
            componentManager.ensureBundledRuntimesExtracted()
            _hardware.value = hardwareProfiler.profile()
            rescanLibrary()
        }
    }

    fun cycleTheme() {
        _themeMode.value = when (_themeMode.value) {
            ThemeMode.DARK_AMOLED -> ThemeMode.LIGHT
            ThemeMode.LIGHT -> ThemeMode.SYSTEM_DEFAULT
            ThemeMode.SYSTEM_DEFAULT -> ThemeMode.DARK_AMOLED
        }
    }

    fun rescanLibrary() {
        viewModelScope.launch {
            _isScanning.value = true
            val roots = listOf(
                File("/storage/emulated/0/DroidExe/Games"),
                File("/storage/emulated/0/Download/Games"),
                File(getApplication<Application>().getExternalFilesDir(null), "Games")
            )
            _games.value = gameScanner.scanLibrary(roots)
            _hardware.value = hardwareProfiler.profile()
            _isScanning.value = false
        }
    }

    fun previewProfileFor(game: GameEntry) {
        viewModelScope.launch {
            val snap = _hardware.value ?: hardwareProfiler.profile().also { _hardware.value = it }
            _selectedProfilePreview.value = orchestrator.resolveProfile(game, snap)
        }
    }

    fun updateGameOverrides(updated: GameEntry) {
        gameScanner.saveGameProfile(updated)
        _games.value = _games.value.map { if (it.id == updated.id) updated else it }
        previewProfileFor(updated)
    }

    fun provisionFolders(game: GameEntry) {
        viewModelScope.launch {
            val updated = gameScanner.provisionGameFolders(game)
            _games.value = _games.value.map { if (it.id == updated.id) updated else it }
        }
    }

    fun importVulkanReport(uri: Uri) {
        viewModelScope.launch {
            val dest = File(getApplication<Application>().filesDir, "droidexe/vulkan_report.json").apply {
                parentFile?.mkdirs()
            }
            getApplication<Application>().contentResolver.openInputStream(uri)?.use { input ->
                dest.outputStream().use { out -> input.copyTo(out) }
            }
            _hardware.value = hardwareProfiler.profile(dest.absolutePath)
        }
    }

    fun fetchUpstreamReleases() {
        viewModelScope.launch { _releases.value = componentManager.fetchUpstreamReleases() }
    }

    fun installRelease(release: UpstreamRelease) {
        viewModelScope.launch { componentManager.downloadAndInstall(release) }
    }

    fun importLocalComponent(uri: Uri) {
        viewModelScope.launch { componentManager.importLocalComponent(uri) }
    }
}
```

```kotlin
// MainActivity.kt
package com.droidexe.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.droidexe.app.model.GameEntry
import com.droidexe.app.runtime.RuntimeActivity
import com.droidexe.app.ui.*
import com.droidexe.app.ui.theme.DroidExeTheme
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class MainActivity : ComponentActivity() {
    private val vm by viewModels<DroidExeViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            val themeMode by vm.themeMode.collectAsStateWithLifecycle()
            val games by vm.games.collectAsStateWithLifecycle()
            val hardware by vm.hardware.collectAsStateWithLifecycle()
            val isScanning by vm.isScanning.collectAsStateWithLifecycle()
            val installed by vm.componentManager.components.collectAsStateWithLifecycle()
            val releases by vm.releases.collectAsStateWithLifecycle()
            val busyProgress by vm.componentManager.busyProgress.collectAsStateWithLifecycle()
            val profilePreview by vm.selectedProfilePreview.collectAsStateWithLifecycle()

            var selectedGame by remember { mutableStateOf<GameEntry?>(null) }
            var showComponents by remember { mutableStateOf(false) }

            val hasAllFiles = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Environment.isExternalStorageManager()
            } else true

            val vulkanPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) vm.importVulkanReport(uri)
            }
            val componentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) vm.importLocalComponent(uri)
            }

            DroidExeTheme(themeMode = themeMode) {
                MainScreen(
                    games = games,
                    hardware = hardware,
                    themeMode = themeMode,
                    hasStoragePermission = hasAllFiles,
                    isScanning = isScanning,
                    onRequestStoragePermission = { openAllFilesSettings() },
                    onCycleTheme = vm::cycleTheme,
                    onRescanLibrary = vm::rescanLibrary,
                    onOpenComponents = { showComponents = true },
                    onImportVulkanReport = { vulkanPicker.launch(arrayOf("application/json", "*/*")) },
                    onSelectGame = { g ->
                        selectedGame = g
                        vm.previewProfileFor(g)
                    },
                    onLaunchGame = { g -> startRuntimeActivity(g, forceFallbackWine = false) }
                )

                selectedGame?.let { g ->
                    GameDetailSheet(
                        game = g,
                        resolvedProfile = profilePreview,
                        onDismiss = { selectedGame = null },
                        onUpdateOverrides = { updated ->
                            selectedGame = updated
                            vm.updateGameOverrides(updated)
                        },
                        onProvisionFolders = vm::provisionFolders,
                        onLaunchDirect = { target ->
                            selectedGame = null
                            startRuntimeActivity(target, forceFallbackWine = false)
                        },
                        onLaunchWineFallback = { target ->
                            selectedGame = null
                            startRuntimeActivity(target, forceFallbackWine = true)
                        }
                    )
                }

                if (showComponents) {
                    ComponentManagerSheet(
                        installed = installed,
                        releases = releases,
                        busyProgress = busyProgress,
                        onDismiss = { showComponents = false },
                        onFetchUpdates = vm::fetchUpstreamReleases,
                        onInstallRelease = vm::installRelease,
                        onImportLocal = { componentPicker.launch(arrayOf("*/*")) },
                        onSetActive = vm.componentManager::setActiveComponent,
                        onDelete = vm.componentManager::deleteComponent
                    )
                }
            }
        }
    }

    private fun openAllFilesSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val intent = Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }
    }

    private fun startRuntimeActivity(game: GameEntry, forceFallbackWine: Boolean) {
        val intent = Intent(this, RuntimeActivity::class.java).apply {
            putExtra(RuntimeActivity.EXTRA_GAME_JSON, Json.encodeToString(game))
            putExtra(RuntimeActivity.EXTRA_FORCE_WINE, forceFallbackWine)
        }
        startActivity(intent)
    }
}
```

```kotlin
// runtime/RuntimeActivity.kt
package com.droidexe.app.runtime

import android.os.Bundle
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.droidexe.app.core.*
import com.droidexe.app.model.GameEntry
import com.droidexe.app.ui.OverlayControls
import com.droidexe.app.ui.theme.DroidExeTheme
import kotlinx.serialization.json.Json

class RuntimeActivity : ComponentActivity() {
    companion object {
        const val EXTRA_GAME_JSON = "extra_game_json"
        const val EXTRA_FORCE_WINE = "extra_force_wine"
    }

    private lateinit var orchestrator: LaunchOrchestrator

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enterImmersiveFullscreen()

        val profiler = HardwareProfiler(this)
        val scanner = GameScanner(this)
        val components = ComponentManager(this)
        orchestrator = LaunchOrchestrator(this, profiler, scanner, components)

        val gameJson = intent.getStringExtra(EXTRA_GAME_JSON) ?: run { finish(); return }
        val game = Json.decodeFromString<GameEntry>(gameJson)
        val forceWine = intent.getBooleanExtra(EXTRA_FORCE_WINE, false)

        orchestrator.launch(game, forceFallbackWine = forceWine)

        setContent {
            val telemetry by orchestrator.telemetry.collectAsStateWithLifecycle()
            DroidExeTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            SurfaceView(ctx).apply {
                                holder.addCallback(object : SurfaceHolder.Callback {
                                    override fun surfaceCreated(holder: SurfaceHolder) {
                                        NativeBridge.bindSurface(
                                            holder.surface,
                                            game.overrides.width,
                                            game.overrides.height
                                        )
                                    }
                                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
                                        NativeBridge.bindSurface(holder.surface, w, h)
                                    }
                                    override fun surfaceDestroyed(holder: SurfaceHolder) {
                                        NativeBridge.bindSurface(null, 0, 0)
                                    }
                                })
                            }
                        }
                    )
                    OverlayControls(
                        telemetry = telemetry,
                        onVirtualKey = { _, _ -> /* Forward to X11/evdev/Ren'Py input FIFO */ },
                        onTrackpadDelta = { _, _ -> /* Forward relative pointer motion */ },
                        onMouseButton = { _, _ -> /* Forward pointer button event */ },
                        onExitSession = {
                            orchestrator.stop("User exited fullscreen")
                            finish()
                        }
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        orchestrator.stop("RuntimeActivity destroyed")
        super.onDestroy()
    }

    private fun enterImmersiveFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }
}
```

---

## 7. Deliverable 7 — Edge-Case Test Matrix & Gradle Build Verification Checklist

### 7.1 Critical Edge-Case Test Matrix

| # | Scenario | Expected Failure Mode if Unhandled | DroidExe Mitigation & Verification Test |
| :- | :--- | :--- | :--- |
| 1 | **Android 11 `MANAGE_EXTERNAL_STORAGE` / Scoped Storage** | `mkdirs()` and `symlink()` silently fail in `/storage/emulated/0/DroidExe/Games` | Prompt via `ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION` banner; verify `Environment.isExternalStorageManager()` returns `true` before provisioning. Test fallback on Android 11 API 30 with mock read-only dir. |
| 2 | **6 GiB RAM / 1.2 GiB Free Baseline OOM** | Android `lmkd` kills main UI or Wine container mid-shader compile | Isolate runtime inside `android:process=":runtime"`, set `WINEDEBUG=fixme-all`, cap `MESA_SHADER_CACHE_MAX_SIZE=256M`, poll `/proc/meminfo` every 1.5s, trim shader cache below 180 MiB available, and display OOM warning pill below 320 MiB. |
| 3 | **Android 10+ W^X `execve` Restriction** | `Permission denied` launching `proot` / `box64` from `filesDir` | Package `libproot.so`, `libproot_loader.so`, `libbox64.so`, `libbox86.so`, `libdroidexe_xsrv.so` under `jniLibs/arm64-v8a/` with `useLegacyPackaging = true` and `android:extractNativeLibs="true"`. |
| 4 | **WOW64 / Box86 vs Box64 Arch Mismatch** | `Exec format error` or Wine crash loading 32-bit `.exe` with `box64` | Inspect PE COFF `Machine` (`0x014C` = PE32 → `WINE_BOX86`, `0x8664` = PE32+ → `WINE_BOX64`, fallback `WINE_WOW64`). Verify via synthetic PE byte tests in `GameScannerTest.kt`. |
| 5 | **Turnip / DXVK / VKD3D Fallback** | Black screen / Vulkan `VK_ERROR_DEVICE_LOST` on incompatible Adreno firmware | Auto-check `/dev/kgsl-3d0` + `vulkan_report.json` capabilities. Downgrade VKD3D → DXVK when timeline semaphores or descriptor indexing are absent. Auto-retry Turnip → System Adreno ICD if startup fails within 10s. |
| 6 | **Ren'Py Python 2.7 vs 3.x + Native C-Extension Blockers** | `ImportError` / `OSError: wrong ELF class` loading `.pyd` / `.dll` in Android Python | Parse `renpy/vc_version.py` + `lib/py2-*` vs `lib/py3-*`. Scan `game/` and `lib/windows-*` for `.pyd`/`.dll`; route directly to Wine or auto-fallback within 15s of early non-zero exit. |
| 7 | **Linux Case-Sensitivity Path Mismatches** | `FileNotFoundError` for `Game/Saves` vs `game/saves` or `StreamingAssets` | Stage 2 auto-provisions canonical dirs and creates lowercase/TitleCase symlinks before launching any binary. |
| 8 | **Corrupted / Malicious Local Archives (`.wcp`/`.tar.xz`/`.zip`)** | Path traversal overwriting app registry or crashing importer | Zero signature restrictions on user drivers, while `canonicalPath.startsWith(canonicalRoot + File.separator)` guards archive extraction targets. |
| 9 | **Snapdragon 855 Core Pinning (`0xF0`)** | Scheduler migrates Box64 JIT thread onto 1.78 GHz Silver cores causing frame-time spikes | `NativeBridge.setPidAffinity(pid, 0xF0L)` enumerates `/proc/<pid>/task/*` threads AND wraps inner command with `taskset -c 4-7`. |
| 10 | **16 KB Page Size Readiness (Android 15+)** | Dynamic linker refuses to load `libdroidexe_native.so` on 16 KB kernels | CMake links with `-Wl,-z,max-page-size=16384` and `-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON`. |

### 7.2 Ready-to-Drop Unit Test (`HardwareProfilerTest.kt`)

```kotlin
package com.droidexe.app

import com.droidexe.app.core.HardwareProfiler
import com.droidexe.app.model.D3dWrapperMode
import com.droidexe.app.model.GraphicsDriverMode
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.RuntimeEnvironment

class HardwareProfilerTest {
    @Test
    fun parseSnapdragon855TopologyPinsCores4To7() {
        val profiler = HardwareProfiler(RuntimeEnvironment.getApplication())
        val fakeCpuInfo = buildString {
            repeat(8) { i ->
                val part = when (i) {
                    in 0..3 -> "0x805"
                    else -> "0x804"
                }
                append("processor\t: $i\nCPU part\t: $part\n\n")
            }
            append("Hardware\t: Qualcomm Technologies, Inc SM8150\n")
        }
        val freqs = mapOf(
            0 to 1_785_600L, 1 to 1_785_600L, 2 to 1_785_600L, 3 to 1_785_600L,
            4 to 2_419_200L, 5 to 2_419_200L, 6 to 2_419_200L, 7 to 2_841_600L
        )
        val topo = profiler.parseCpuTopology(fakeCpuInfo, freqs)
        assertEquals(listOf(0, 1, 2, 3), topo.littleCores)
        assertEquals(listOf(4, 5, 6), topo.bigCores)
        assertEquals(listOf(7), topo.primeCores)
        assertEquals("0xF0", topo.recommendedPerformanceMaskHex)
    }

    @Test
    fun parseMemoryProfileFlags6GbAsLowRam() {
        val profiler = HardwareProfiler(RuntimeEnvironment.getApplication())
        val memInfo = """
            MemTotal:       5662310 kB
            MemAvailable:   1228800 kB
            SwapTotal:      1048576 kB
            SwapFree:        900000 kB
        """.trimIndent()
        val mem = profiler.parseMemoryProfile(memInfo)
        assertTrue(mem.isLowRamClass)
        assertEquals(256, mem.recommendedShaderCacheCapMiB)
        assertEquals(320, mem.oomKillGuardMiB)
    }

    @Test
    fun parseVulkanReportDowngradesVkd3dWhenTimelineMissing() {
        val profiler = HardwareProfiler(RuntimeEnvironment.getApplication())
        val json = """
            {
              "properties": {
                "deviceName": "Adreno (TM) 640",
                "vendorID": "0x5143",
                "apiVersion": "1.1.128",
                "driverVersion": "512.415.0"
              },
              "features": { "textureCompressionBC": true, "transformFeedback": false },
              "extensions": ["VK_KHR_swapchain"]
            }
        """.trimIndent()
        val caps = profiler.parseVulkanReportJson(json, "test")
        assertFalse(caps.timelineSemaphores)
        assertFalse(profiler.canRunVkd3d(caps, GraphicsDriverMode.SYSTEM_VULKAN))
        assertEquals(
            D3dWrapperMode.DXVK_LEGACY_ASYNC,
            profiler.recommendD3dWrapper(caps, GraphicsDriverMode.SYSTEM_VULKAN, D3dWrapperMode.AUTO)
        )
    }
}
```

### 7.3 Gradle Build & Device Verification Checklist

When moving from this report to an actual build in Android Studio / CLI:

```bash
# 1. Verify Kotlin/Compose compilation & NDK CMake build (arm64-v8a)
./gradlew :app:assembleDebug

# 2. Run local JVM + Robolectric unit tests (PE parser, CPU topology, Vulkan report parser)
./gradlew :app:testDebugUnitTest

# 3. Verify 16 KB ELF alignment of libdroidexe_native.so
llvm-objdump -p app/build/intermediates/stripped_native_libs/debug/stripDebugDebugSymbols/out/lib/arm64-v8a/libdroidexe_native.so | grep LOAD

# 4. Verify native executables are uncompressed/extracted into nativeLibraryDir
unzip -l app/build/outputs/apk/debug/app-debug.apk | grep -E "lib/(arm64-v8a)/lib(proot|box64|box86|droidexe)"

# 5. Device Smoke Checklist (Redmi K20 Pro / Android 11 / 6 GiB RAM):
#    [ ] Grant All-Files Access -> banner disappears immediately
#    [ ] Import real vulkan_report.json -> header updates GPU/VK version live
#    [ ] Place Unity IL2CPP title + Ren'Py 7 (Py2) + Ren'Py 8 (Py3) + Win32 PE32 in /DroidExe/Games
#    [ ] Verify GameScanner tags each engine & creates game/saves/, AppData/LocalLow/, symlinks
#    [ ] Confirm Landscape carousel responds to D-pad Left/Right, A/Enter=PLAY, X/Y=Profile
#    [ ] Launch Win64/Unity title -> confirm PID threads pinned to 0xF0 via: adb shell taskset -p <pid>
#    [ ] Confirm Ren'Py title with dummy game/test.pyd routes automatically to Wine fallback
#    [ ] Import unsigned local .wcp / .so driver via Component Manager -> appears active immediately
#    [ ] Toggle Dark AMOLED (#000000 / #42FFB0) / Light (#F5F8F6 / #008F65) / System Default
#    [ ] Press Overlay Exit -> confirm zero orphaned proot/wine/box64 processes and temp X0 socket deleted
```
