#!/usr/bin/env python3
"""Extract structured data from the open-source sources studied for DroidExe.

Usage:
    python3 extract_sources.py --gamenative DIR --winlator DIR --winlator-app DIR \
        --gamehub-lite DIR --out DIR

Writes JSON data files plus a SUMMARY.md. It records facts (file inventories,
manifest permissions, dependency versions, env-var tables, patch lists); it does
not copy source code.
"""
import argparse
import collections
import json
import os
import re
import subprocess
import xml.etree.ElementTree as ET

ANDROID_NS = "{http://schemas.android.com/apk/res/android}"


def write_json(path, data):
    with open(path, "w", encoding="utf-8") as f:
        json.dump(data, f, indent=2, ensure_ascii=False, sort_keys=False)
        f.write("\n")


def read(path):
    with open(path, encoding="utf-8", errors="replace") as f:
        return f.read()


def git_meta(repo):
    def g(*args):
        try:
            return subprocess.check_output(["git", "-C", repo, *args], text=True,
                                           stderr=subprocess.DEVNULL).strip()
        except Exception:
            return None
    return {
        "commit": g("log", "-1", "--format=%H"),
        "date": g("log", "-1", "--format=%ci"),
        "subject": g("log", "-1", "--format=%s"),
    }


def file_inventory(root):
    """Count files by extension and by top-level directory, skipping .git."""
    by_ext = collections.Counter()
    by_top = collections.Counter()
    total = 0
    size = 0
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames[:] = [d for d in dirnames if d != ".git"]
        for name in filenames:
            full = os.path.join(dirpath, name)
            rel = os.path.relpath(full, root)
            total += 1
            try:
                size += os.path.getsize(full)
            except OSError:
                pass
            ext = os.path.splitext(name)[1].lower() or "(none)"
            by_ext[ext] += 1
            top = rel.split(os.sep)[0] if os.sep in rel else "(root)"
            by_top[top] += 1
    return {
        "total_files": total,
        "total_bytes": size,
        "by_extension": dict(by_ext.most_common()),
        "by_top_level_dir": dict(by_top.most_common()),
    }


def manifest_info(path):
    if not os.path.exists(path):
        return None
    root = ET.parse(path).getroot()
    perms = sorted({e.get(ANDROID_NS + "name") for e in root.iter("uses-permission")} - {None})
    feats = sorted({e.get(ANDROID_NS + "name") for e in root.iter("uses-feature")} - {None})
    sdk = root.find("uses-sdk")
    components = {}
    app = root.find("application")
    if app is not None:
        for kind in ("activity", "service", "receiver", "provider"):
            names = []
            for e in app.iter(kind):
                names.append({
                    "name": e.get(ANDROID_NS + "name"),
                    "exported": e.get(ANDROID_NS + "exported"),
                    "process": e.get(ANDROID_NS + "process"),
                })
            components[kind] = names
        components["application_attributes"] = {
            k.replace(ANDROID_NS, ""): v for k, v in app.attrib.items()
        }
    return {
        "package": root.get("package"),
        "version_name": root.get(ANDROID_NS + "versionName"),
        "version_code": root.get(ANDROID_NS + "versionCode"),
        "min_sdk": sdk.get(ANDROID_NS + "minSdkVersion") if sdk is not None else None,
        "target_sdk": sdk.get(ANDROID_NS + "targetSdkVersion") if sdk is not None else None,
        "permissions": perms,
        "features": feats,
        "components": components,
    }


def gradle_info(path):
    if not os.path.exists(path):
        return None
    text = read(path)
    info = {}
    for key in ("versionCode", "versionName", "namespace", "applicationId"):
        m = re.search(r"\b" + key + r"\s*[=(]?\s*\"?([^\s\"\)]+)\"?", text)
        if m:
            info[key] = m.group(1)
    deps = []
    for line in text.splitlines():
        s = line.strip()
        if re.match(r"^(implementation|api|ksp|kapt|compileOnly|runtimeOnly|testImplementation|"
                    r"androidTestImplementation|classpath|coreLibraryDesugaring)\b", s):
            deps.append(s)
    # Every SDK declaration with its line, because build files set these per build type/flavor.
    sdk_decls = []
    for n, line in enumerate(text.splitlines(), 1):
        m = re.search(r"\b(compileSdk|minSdk|targetSdk|minSdkVersion|targetSdkVersion|compileSdkVersion)"
                      r"\s*(?:=|\s)\s*(\d+)", line)
        if m:
            sdk_decls.append({"line": n, "key": m.group(1), "value": int(m.group(2)),
                              "text": line.strip()})
    info["sdk_declarations"] = sdk_decls
    info["dependency_lines"] = deps
    info["dependency_count"] = len(deps)
    return info


def toml_libraries(path):
    if not os.path.exists(path):
        return None
    text = read(path)
    out = {"versions": {}, "libraries": {}, "plugins": {}}
    section = None
    for line in text.splitlines():
        s = line.strip()
        if not s or s.startswith("#"):
            continue
        m = re.match(r"^\[(.+)\]$", s)
        if m:
            section = m.group(1)
            continue
        if section in out and "=" in s:
            key, _, val = s.partition("=")
            out[section][key.strip()] = val.strip()
    out["counts"] = {k: len(v) for k, v in out.items() if isinstance(v, dict)}
    return out


KOTLIN_DECL = re.compile(r"^\s*(?:public |private |internal |data |sealed |abstract |open |enum |"
                         r"value |inline |const |override )*(class|object|interface|fun|val|var)\s+"
                         r"(?:<[^>]*>\s*)?([A-Za-z_][A-Za-z0-9_]*)", re.M)
JAVA_DECL = re.compile(r"^\s*(?:public |private |protected |static |final |abstract )*"
                       r"(class|interface|enum)\s+([A-Za-z_][A-Za-z0-9_]*)", re.M)


def source_index(src_root, exts):
    """Per-package file list: file name, line count, declared top-level names. No source text."""
    packages = collections.OrderedDict()
    for dirpath, dirnames, filenames in os.walk(src_root):
        dirnames[:] = [d for d in dirnames if d != ".git"]
        for name in sorted(filenames):
            if os.path.splitext(name)[1].lower() not in exts:
                continue
            full = os.path.join(dirpath, name)
            text = read(full)
            pkg_m = re.search(r"^package\s+([\w.]+)", text, re.M)
            pkg = pkg_m.group(1) if pkg_m else os.path.relpath(dirpath, src_root)
            decls = []
            if name.endswith(".kt"):
                decls = [m.group(2) for m in KOTLIN_DECL.finditer(text)
                         if m.group(1) in ("class", "object", "interface")][:60]
            elif name.endswith(".java"):
                decls = [m.group(2) for m in JAVA_DECL.finditer(text)][:60]
            packages.setdefault(pkg, []).append({
                "file": name,
                "lines": text.count("\n") + 1,
                "declares": decls,
            })
    summary = {p: {"files": len(f), "lines": sum(x["lines"] for x in f)} for p, f in packages.items()}
    return {"packages": summary, "files": packages}


def gamefix_index(path):
    """Store ID + fix class names for each gamefixes file. No code is copied."""
    out = []
    if not os.path.isdir(path):
        return out
    for name in sorted(os.listdir(path)):
        full = os.path.join(path, name)
        if not name.endswith(".kt") or os.path.isdir(full):
            continue
        text = read(full)
        m = re.match(r"^(STEAM|GOG|EPIC|CUSTOM_GAME)_(.+)\.kt$", name)
        store = m.group(1) if m else None
        ident = m.group(2) if m else None
        fix_types = sorted(set(re.findall(r"\b([A-Z][A-Za-z]+Fix)\b", text)))
        fix_types = [t for t in fix_types if t != "GameFix"]
        gid = re.search(r"gameId\s*=\s*\"([^\"]+)\"", text)
        out.append({
            "file": name,
            "store": store,
            "identifier": ident,
            "game_id_in_code": gid.group(1) if gid else None,
            "fix_types": fix_types,
            "lines": text.count("\n") + 1,
        })
    return out


def rules_ini(path):
    """Engine/file rules from filedetect/rules.ini, parsed into a table."""
    if not os.path.exists(path):
        return None
    sections = collections.OrderedDict()
    section = None
    for raw in read(path).splitlines():
        line = raw.strip()
        if not line or line.startswith(";"):
            continue
        m = re.match(r"^\[(.+)\]$", line)
        if m:
            section = m.group(1)
            sections.setdefault(section, [])
            continue
        if section is None or "=" not in line:
            continue
        name_part, _, rest = line.partition("=")
        name = name_part.strip()
        pattern, _, comment = rest.partition(";")
        sections[section].append({
            "rule": name,
            "pattern": pattern.strip(),
            "comment": comment.strip() or None,
        })
    return {k: v for k, v in sections.items()}


def native_modules(cpp_root):
    out = []
    cmake = os.path.join(cpp_root, "CMakeLists.txt")
    targets = []
    if os.path.exists(cmake):
        targets = re.findall(r"add_library\(\s*([\w.-]+)", read(cmake))
    for name in sorted(os.listdir(cpp_root)) if os.path.isdir(cpp_root) else []:
        full = os.path.join(cpp_root, name)
        if os.path.isdir(full):
            files = []
            for dp, _, fns in os.walk(full):
                files += [f for f in fns if os.path.splitext(f)[1].lower() in
                          (".c", ".cc", ".cpp", ".h", ".hpp", ".s", ".asm", ".java", ".kt")]
            out.append({"dir": name, "source_files": len(files)})
    return {"cmake_library_targets": targets, "directories": out}


def box64_env_table(box_dir, preset_file):
    """Box64 preset -> env var table, and the RCField list (available Box64 variables)."""
    result = {"presets": {}, "rc_fields": []}
    pf = os.path.join(box_dir, preset_file)
    if os.path.exists(pf):
        text = read(pf)
        # Split the getEnvVars-like body on branches "if (id.equals(Box64Preset.X))"
        # Winlator uses Box64Preset.X; GameNative uses Box86_64Preset.X with a ucPrefix variable.
        blocks = re.split(r"(?:else )?if \(id\.(?:equals|startsWith)\((?:Box64|Box86_64)Preset\.(\w+)\)\)", text)
        # blocks: [pre, NAME1, body1, NAME2, body2, ...]
        for i in range(1, len(blocks) - 1, 2):
            name = blocks[i]
            body = blocks[i + 1]
            vars_ = re.findall(r"envVars\.put\(\s*(?:ucPrefix\s*\+\s*)?\"([A-Z0-9_]*)\",\s*\"([^\"]*)\"\)", body)
            vars_ = [(("{PREFIX}" + k) if k.startswith("_") else k, v) for k, v in vars_]
            if vars_:
                result["presets"][name] = dict(vars_)
    rc = None
    for dp, _, fns in os.walk(box_dir):
        if "RCField.java" in fns:
            rc = os.path.join(dp, "RCField.java")
            break
    if rc:
        for name, flag in re.findall(r"^\s*([A-Z0-9_]+)\(\"[A-Z0-9_]+\",\s*(true|false)\)",
                                     read(rc), re.M):
            result["rc_fields"].append({"name": name, "flag": flag == "true"})
    return result


def components_index(comp_root):
    out = {}
    if not os.path.isdir(comp_root):
        return out
    for name in sorted(os.listdir(comp_root)):
        full = os.path.join(comp_root, name)
        if not os.path.isdir(full):
            continue
        items = sorted(f for f in os.listdir(full) if f.endswith(".tzst") or f.endswith(".msi"))
        idx = os.path.join(full, "index.txt")
        out[name] = {"packages": items,
                     "index_txt": read(idx).splitlines() if os.path.exists(idx) else None}
    return out


def gamehub_lite(root, out_dir):
    res = {}
    for fname in ("files_to_add.txt", "files_to_delete.txt", "files_to_patch.txt"):
        path = os.path.join(root, "patches", fname)
        lines = [l.strip() for l in read(path).splitlines() if l.strip()] if os.path.exists(path) else []
        res[fname] = {"count": len(lines)}
        top = collections.Counter()
        for l in lines:
            parts = l.split("/")
            key = "/".join(parts[:3]) if len(parts) >= 3 else l
            top[key] += 1
        res[fname]["top_prefixes_3_levels"] = dict(top.most_common(60))
        write_json(os.path.join(out_dir, "gamehub_lite_" + fname.replace(".txt", ".json")), {
            "count": len(lines), "paths": lines})
    res["diff_patch_files"] = sum(len(f) for _, _, f in os.walk(os.path.join(root, "patches", "diffs")))
    res["new_files"] = sum(len(f) for _, _, f in os.walk(os.path.join(root, "patches", "new_files")))
    res["binary_replacements"] = sorted(os.listdir(os.path.join(root, "patches", "binary_replacements"))) \
        if os.path.isdir(os.path.join(root, "patches", "binary_replacements")) else []
    vm = re.search(r"^VARIANTS=\"([^\"]*)\"", read(os.path.join(root, "patch.sh")), re.M)
    res["variants"] = [dict(zip(("name", "package"), pair.split(":", 1)))
                       for pair in (vm.group(1).split() if vm else [])]
    res["extension_dir"] = file_inventory(os.path.join(root, "extension"))
    res["revanced_dir"] = file_inventory(os.path.join(root, "revanced"))
    return res


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--gamenative", required=True)
    ap.add_argument("--winlator", required=True)
    ap.add_argument("--winlator-app", required=True)
    ap.add_argument("--gamehub-lite", required=True)
    ap.add_argument("--out", required=True)
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)

    gn, wc, wa, gl = a.gamenative, a.winlator, a.winlator_app, a.gamehub_lite
    gn_app = os.path.join(gn, "app", "src", "main")
    wa_main = os.path.join(wa, "app", "src", "main")

    # --- GameNative ---
    gn_data = {
        "repo": git_meta(gn),
        "inventory": file_inventory(gn),
        "manifest": manifest_info(os.path.join(gn_app, "AndroidManifest.xml")),
        "gradle_app": gradle_info(os.path.join(gn, "app", "build.gradle.kts")),
        "version_catalog": toml_libraries(os.path.join(gn, "gradle", "libs.versions.toml")),
        "java_kotlin_sources": source_index(os.path.join(gn_app, "java"), {".kt", ".java"}),
        "test_sources": source_index(os.path.join(gn, "app", "src", "test"), {".kt", ".java"}),
        "gamefixes": gamefix_index(os.path.join(gn_app, "java", "app", "gamenative", "gamefixes")),
        "filedetect_rules": rules_ini(os.path.join(gn_app, "assets", "filedetect", "rules.ini")),
        "native": native_modules(os.path.join(gn_app, "cpp")),
        "box64_and_env": box64_env_table(os.path.join(gn_app, "java", "com", "winlator", "box86_64"),
                                         "Box86_64PresetManager.java"),
        "driver_and_catalog_manifest": json.loads(read(os.path.join(gn, "manifest.json"))),
        "recommendations": json.loads(read(os.path.join(gn, "recommendations.json"))),
    }
    write_json(os.path.join(a.out, "gamenative.json"), gn_data)

    # --- Winlator components repo ---
    wc_data = {
        "repo": git_meta(wc),
        "inventory": file_inventory(wc),
        "components": components_index(os.path.join(wc, "installable_components")),
        "input_control_profiles": sorted(
            f[:-4] for f in os.listdir(os.path.join(wc, "input_controls")) if f.endswith(".icp"))
        if os.path.isdir(os.path.join(wc, "input_controls")) else [],
        "wine_addons": sorted(os.listdir(os.path.join(wc, "wine_addons")))
        if os.path.isdir(os.path.join(wc, "wine_addons")) else [],
        "submodules": read(os.path.join(wc, ".gitmodules")) if os.path.exists(os.path.join(wc, ".gitmodules")) else None,
    }
    write_json(os.path.join(a.out, "winlator_components.json"), wc_data)

    # --- Winlator app ---
    wa_data = {
        "repo": git_meta(wa),
        "inventory": file_inventory(wa),
        "manifest": manifest_info(os.path.join(wa_main, "AndroidManifest.xml")),
        "gradle_app": gradle_info(os.path.join(wa, "app", "build.gradle")),
        "java_sources": source_index(os.path.join(wa_main, "java"), {".java", ".kt"}),
        "box64": box64_env_table(os.path.join(wa_main, "java", "com", "winlator", "box64"),
                                 "Box64PresetManager.java"),
        "graphics_drivers": re.findall(r"public static final String (\w+) = \"([^\"]+)\"",
                                       read(os.path.join(wa_main, "java", "com", "winlator", "container",
                                                         "GraphicsDrivers.java"))),
        "dx_wrappers": re.findall(r"public static final String (\w+) = \"([^\"]+)\"",
                                  read(os.path.join(wa_main, "java", "com", "winlator", "container",
                                                    "DXWrappers.java"))),
        "xenvironment_components": sorted(
            f[:-5] for f in os.listdir(os.path.join(wa_main, "java", "com", "winlator", "xenvironment", "components"))
            if f.endswith(".java")) if os.path.isdir(os.path.join(wa_main, "java", "com", "winlator", "xenvironment", "components")) else [],
    }
    write_json(os.path.join(a.out, "winlator_app.json"), wa_data)

    # --- GameHub Lite patch repo ---
    gl_data = {
        "repo": git_meta(gl),
        "inventory": file_inventory(gl),
        "patch_set": gamehub_lite(gl, a.out),
    }
    write_json(os.path.join(a.out, "gamehub_lite.json"), gl_data)

    print("wrote", a.out)


if __name__ == "__main__":
    main()
