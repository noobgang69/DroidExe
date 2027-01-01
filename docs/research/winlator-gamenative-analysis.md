# Winlator and GameNative: source analysis

Purpose: learn how the two most relevant open-source Android PC-game runners are built, so DroidExe can borrow design ideas. No code is copied. Both projects are open source, so this was done by reading their source, not by reverse-engineering binaries.

## Sources studied

| Project | Repo | Commit | License |
|---|---|---|---|
| Winlator (components) | `brunodev85/winlator` | `21fb449` (2026-12-10) | LGPL-2.1 |
| Winlator (Android app) | `brunodev85/winlator-app` (git submodule of the above) | `6179f85` (2026-12-29) | LGPL-2.1 |
| GameNative | `utkarshdalal/GameNative` | `7d1aa36` (2026-12-31), v1.4.3 | GPL-3.0 |

Notes:
- The Winlator components repo holds prebuilt packages (`.tzst`). Its `app`, `vortek`, and `gladio` directories are git submodules, and `vortek` and `gladio` are empty in this clone.
- GameNative vendors a copy of Winlator's Java code under `app/src/main/java/com/winlator/`. Because GameNative is GPL-3 and Winlator is LGPL-2.1, that combination is consistent, but reuse of any code still has to follow the license terms.

## Winlator: architecture

**Pieces**
- **Container** (`container/`): a per-game Wine prefix with its own settings. Files: `Container.java`, `ContainerManager.java`, `Shortcut.java`, `ShortcutCreator.java`.
- **Graphics drivers** (`container/GraphicsDrivers.java`): `turnip`, `vortek`, `zink`, `virgl`, `gladio`. Default Vulkan driver is `vortek`, default OpenGL driver is `gladio`.
- **DirectX wrappers** (`container/DXWrappers.java`): `wined3d`, `dxvk`, `vkd3d`, `cnc-ddraw`, `d7vk`.
- **Box64 presets** (`box64/Box64PresetManager.java`): named sets of `BOX64_DYNAREC_*` variables. Presets: `STABILITY`, `CONSERVATIVE`, `INTERMEDIATE`, `PERFORMANCE`, plus user-defined `CUSTOM` presets.
- **Environment components** (`xenvironment/components/`): the X server, the Vortek/VirGL renderers, ALSA and PulseAudio, SysV shared memory, the guest program launcher, and a network-info updater.
- **X server** (`xserver/`, `widget/XServerView.java`): an X server written in Java and run inside the app.
- **Input** (`inputcontrols/`, and the `input_controls/` asset folder): on-screen controls with about 55 built-in per-game layouts (`.icp` files).

**Launch flow (`GuestProgramLauncherComponent.java`)**
1. Set the runtime environment: `HOME`, `PATH`, `LD_LIBRARY_PATH`, `BOX64_LD_LIBRARY_PATH`, and `DISPLAY=:0`.
2. Set Box64 defaults: `BOX64_DYNAREC=1`, `BOX64_DYNACACHE=0`, `BOX64_NOBANNER`, and a host-extension exclusion (`BOX64_DYNAREC_NOHOSTEXT=lrcpc2`).
3. Optional logging and trace files (`BOX64_LOG`, `BOX64_DYNAREC_MISSING`, `BOX64_TRACE_FILE`).
4. Apply the chosen Box64 preset, then write a Box64 rc file (`BOX64_RCFILE`).
5. Start the X server and renderer components, then run the Windows program through Wine.

**Unity-specific handling**
- The Box64 presets set `BOX64_UNITYPLAYER=1` for some presets and `0` for others. Winlator's README also recommends the `Stability` preset, or the exec argument `-force-gfx-direct`, to fix instability in Unity games.
- Box64 has a built-in `UnityPlayer` switch, so this is handled in Box64 itself, not by an engine detector in the app.

**Ren'Py**: the Winlator app has no Ren'Py-specific code.

## GameNative: architecture

**Pieces** (`app/src/main/java/app/gamenative/`)
- **Runtime** (`runtime/`): `GameRuntime` is the interface. `WineRuntime` wraps Winlator's container. `WebViewRuntime` runs HTML5 games without Wine.
- **Stores** (`steam/`, `data/`, `api/`, `billing/`): Steam, Epic, GOG, and Amazon libraries, with cloud saves in `sync/` and `savesync`.
- **Game fixes** (`gamefixes/`): about 45 per-title fixes, each keyed to a store ID (for example `STEAM_220.kt`, `GOG_1454315831.kt`, `EPIC_*.kt`). Fix types (`gamefixes/types/`) include `BinaryPatchFix`, `IniFileFix`, `DotNetFrameworkFix`, `PrefixIniKeyFix`, `LaunchArgFix`, `DeleteFolderFix`, and `PrefixFileFix`.
- **Optimize** (`optimize/`, about 22 files): matches a game to a known profile. `EngineHint.kt` guesses the engine from folder contents: Unreal, Unity, Source, Godot, id Tech, GameMaker, RE Engine, Frostbite, CryEngine. It looks at up to 3 folder levels and 500 directories.
- **Shader cache** (`shadercache/`): Fossilize-based pipeline caches, with upload and staged pools.
- **Display** (`display/`): a Gamescope-style scaling and display layer, plus DRM support.
- **Mods** (`mods/`): mod management, including FOMOD installers and Bethesda plugin handling.
- **Native modules** (`app/src/main/cpp/`): `proot`, `virglrenderer`, `lsfg`, `sevenzx`, `gnaffinity` (CPU affinity), `gncounters`, `gnoverlay`, `evshim`, `xconnectorpatch`, and `steambootstrap`.
- **HTML5 host** (`html5/`): an asset interceptor, an engine fingerprinter, and a save-sync layer.
- **Engine detection for web games**: `EngineSignature.kt` includes Unity WebGL (`Build/*.loader.js`) and Godot Web (`.pck` plus `.wasm`).

**File-type rules**: `assets/filedetect/rules.ini` contains regex rules per engine. For example, Ren'Py is detected by a `renpy` folder or a `.rpyb` file.

**Unity and Ren'Py support**
- Unity: `EngineHint` and the Unity WebGL signature for detection. The Box64 Unity flag applies to Wine games.
- Ren'Py: detected only through `rules.ini`. No Ren'Py launch or tuning code was found.

## What DroidExe can borrow (design only)

1. **Engine detection from files**: use cheap file-tree rules, as GameNative does, with a clear confidence order. Unity and Ren'Py checks are already in `rules.ini` and `EngineHint`.
2. **Per-game fix registry**: a table keyed by store or folder ID, with small typed fix classes (launch args, INI edits, prefix files).
3. **Preset-driven Box64 tuning**: named presets (stability, balanced, performance) plus custom presets, as in `Box64PresetManager`.
4. **Runtime interface**: a `GameRuntime` abstraction so Wine and non-Wine (WebView or native) launches share one flow.
5. **Shader cache**: a later-stage feature. Cache recording and upload is a big task in itself.

## Cautions
- Both projects are in active development. Commits above are from late December 2026, and behavior can change quickly.
- Winlator's components depend on Wine, Box64, DXVK, VKD3D, and Mesa Turnip builds. Those are separate upstream projects with their own licenses.
- Device notes: the Redmi K20 Pro Vulkan report (Adreno 640, Vulkan 1.1.87) has failing integer-division and pipeline-cache-threading checks. Those are the areas to test first with any translation layer.
