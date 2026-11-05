"""Read-only release APK checks; standard library only. See M06-P02-T02 report."""
import argparse
import hashlib
import json
import struct
import zipfile
import xml.etree.ElementTree as ET
from pathlib import Path


def audit(apk, manifest, file_paths, backup_rules):
    android = "{http://schemas.android.com/apk/res/android}"
    root = ET.parse(manifest).getroot()
    app = root.find("application")
    checks = {}
    checks["release_package"] = root.get("package") == "app.daftar"
    checks["not_debuggable"] = app.get(android + "debuggable", "false") == "false"
    checks["not_test_only"] = app.get(android + "testOnly", "false") == "false"
    checks["backup_disabled"] = app.get(android + "allowBackup") == "false"
    checks["legacy_backup_disabled"] = app.get(android + "fullBackupContent") == "false"
    checks["extraction_rules_present"] = bool(app.get(android + "dataExtractionRules"))
    permissions = sorted(n.get(android + "name") for n in root.findall("uses-permission"))
    prohibited = {"INTERNET", "ACCESS_NETWORK_STATE", "CAMERA", "READ_EXTERNAL_STORAGE",
                  "WRITE_EXTERNAL_STORAGE", "READ_MEDIA_IMAGES", "MANAGE_EXTERNAL_STORAGE",
                  "SCHEDULE_EXACT_ALARM", "USE_EXACT_ALARM"}
    checks["no_prohibited_permissions"] = not any(p.split(".")[-1] in prohibited for p in permissions)
    allowed_exports = {
        "app.daftar.MainActivity": None,
        "app.daftar.navigation.ExpenseShortcutActivity": None,
        "androidx.work.impl.background.systemjob.SystemJobService": "android.permission.BIND_JOB_SERVICE",
        "androidx.work.impl.diagnostics.DiagnosticsReceiver": "android.permission.DUMP",
        "androidx.profileinstaller.ProfileInstallReceiver": "android.permission.DUMP",
    }
    exports = []
    providers = []
    for n in app:
        if n.tag not in {"activity", "activity-alias", "provider", "service", "receiver"}:
            continue
        name = n.get(android + "name")
        if n.tag == "provider":
            providers.append({"name": name, "exported": n.get(android + "exported"),
                              "grantUriPermissions": n.get(android + "grantUriPermissions")})
        if n.get(android + "exported") == "true":
            exports.append({"name": name, "permission": n.get(android + "permission")})
    checks["exported_components_reviewed"] = all(
        e["name"] in allowed_exports and e["permission"] == allowed_exports[e["name"]] for e in exports)
    checks["no_exported_provider"] = all(p["exported"] == "false" for p in providers)
    shortcut_entries = [n for n in app.findall("activity")
                        if n.get(android + "name") == "app.daftar.navigation.ExpenseShortcutActivity"]
    checks["shortcut_forwarder_isolated"] = len(shortcut_entries) == 1 and (
        shortcut_entries[0].get(android + "taskAffinity") == "" and
        shortcut_entries[0].get(android + "noHistory") == "true" and
        shortcut_entries[0].get(android + "excludeFromRecents") == "true")
    checks["no_benchmark_helper"] = not any("PerformanceFixtureActivity" in n.get(android + "name", "") for n in app)
    file_providers = [n for n in app.findall("provider")
                      if n.get(android + "name") == "androidx.core.content.FileProvider"]
    checks["file_provider_authority_and_grants"] = len(file_providers) == 1 and (
        file_providers[0].get(android + "authorities") == "app.daftar.files" and
        file_providers[0].get(android + "grantUriPermissions") == "true")
    checks["no_debug_probe"] = not any("Probe" in n.get(android + "name", "") for n in app)
    paths = ET.parse(file_paths).getroot()
    checks["file_provider_paths_are_narrow"] = sorted(
        (n.tag, n.get("name"), n.get("path")) for n in paths) == [
        ("cache-path", "share", "share/"), ("files-path", "capture", "attachments/capture/")]
    backup = ET.parse(backup_rules).getroot()
    required_domains = {"root", "file", "database", "sharedpref", "external"}
    checks["backup_rules_exclude_app_storage"] = all(
        (node := backup.find(kind)) is not None and not node.findall("include") and
        required_domains.issubset({n.get("domain") for n in node.findall("exclude") if n.get("path") == "."})
        for kind in ("cloud-backup", "device-transfer"))
    libraries = []
    with zipfile.ZipFile(apk) as archive, open(apk, "rb") as raw:
        profiles = [entry for entry in archive.infolist() if entry.filename == "assets/dexopt/baseline.prof"]
        checks["baseline_profile_packaged"] = len(profiles) == 1 and (
            0 < profiles[0].file_size < 1_500_000 and
            archive.read(profiles[0])[:4] == b"pro\x00")
        for entry in archive.infolist():
            if not entry.filename.endswith(".so"):
                continue
            data = archive.read(entry)
            if data[:4] != b"\x7fELF":
                raise ValueError("Native library is not ELF: " + entry.filename)
            endian = "<" if data[5] == 1 else ">"
            if data[4] == 2:
                phoff = struct.unpack_from(endian + "Q", data, 32)[0]
                phsize, phnum = struct.unpack_from(endian + "HH", data, 54)
                fmt = endian + "IIQQQQQQ"
                offset_index, virtual_index, align_index = 2, 3, 7
            elif data[4] == 1:
                phoff = struct.unpack_from(endian + "I", data, 28)[0]
                phsize, phnum = struct.unpack_from(endian + "HH", data, 42)
                fmt = endian + "IIIIIIII"
                offset_index, virtual_index, align_index = 1, 2, 7
            else:
                raise ValueError("Unknown ELF class")
            loads = []
            for i in range(phnum):
                header = struct.unpack_from(fmt, data, phoff + i * phsize)
                if header[0] == 1:
                    loads.append({"offset": header[offset_index], "virtual": header[virtual_index],
                                  "alignment": header[align_index]})
            elf_ok = bool(loads) and all(h["alignment"] >= 16384 and
                h["offset"] % 16384 == h["virtual"] % 16384 for h in loads)
            raw.seek(entry.header_offset)
            local = raw.read(30)
            name_len, extra_len = struct.unpack_from("<HH", local, 26)
            data_offset = entry.header_offset + 30 + name_len + extra_len
            stored = entry.compress_type == zipfile.ZIP_STORED
            libraries.append({"path": entry.filename, "elf_bits": 64 if data[4] == 2 else 32,
                "sha256": hashlib.sha256(data).hexdigest(),
                "load_segments": loads, "elf_16k": elf_ok, "stored": stored,
                "zip_data_offset": data_offset, "zip_16k": not stored or data_offset % 16384 == 0})
    checks["native_libraries_present"] = bool(libraries)
    checks["all_elf_load_segments_16k"] = bool(libraries) and all(n["elf_16k"] for n in libraries)
    checks["all_64bit_elf_load_segments_16k"] = any(n["elf_bits"] == 64 for n in libraries) and all(
        n["elf_16k"] for n in libraries if n["elf_bits"] == 64)
    checks["all_uncompressed_native_zip_offsets_16k"] = all(n["zip_16k"] for n in libraries)
    return {"apk": str(apk.resolve()), "sha256": hashlib.sha256(apk.read_bytes()).hexdigest(),
            "decoded_manifest": str(manifest.resolve()), "decoded_file_paths": str(file_paths.resolve()),
            "decoded_backup_rules": str(backup_rules.resolve()), "checks": checks,
            "permissions": permissions, "exported_components": exports, "providers": providers,
            "native_libraries": libraries, "passed": all(checks.values()),
            "limits": "Static artifact checks only; not runtime 16KB or a human security signoff."}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", required=True, type=Path)
    parser.add_argument("--manifest", required=True, type=Path,
                        help="Decoded XML from apkanalyzer manifest print on this APK")
    parser.add_argument("--file-paths", required=True, type=Path)
    parser.add_argument("--backup-rules", required=True, type=Path)
    parser.add_argument("--out", required=True, type=Path)
    args = parser.parse_args()
    result = audit(args.apk, args.manifest, args.file_paths, args.backup_rules)
    args.out.write_text(json.dumps(result, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(json.dumps({"passed": result["passed"], "checks": result["checks"],
                      "native_libraries": len(result["native_libraries"])}, indent=2))
    raise SystemExit(0 if result["passed"] else 1)
