#!/usr/bin/env python3
"""离线组装或复核 APK 内的 dsh 运行时。"""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import sys
import tempfile
import zipfile
import zlib


SCRIPTS = Path(__file__).resolve().parent
SEED = SCRIPTS / "dsh-seed"
OUT = SCRIPTS.parent / "app/src/arm64/assets/dsh"
OLD_ZIP_BY_ABI = {
    "arm64-v8a": "~/workspace/agent-container-v02/work/src-v107/app/src/arm64/assets/dsh-runtime.zip",
    "x86_64": "~/workspace/agent-container-v02/work/src-v107/app/src/x64/assets/dsh-runtime.zip",
}
PIN_BY_ABI = {
    "arm64-v8a": "a599544240b7354c7d9e3bdb957b3da064666a22758c3e1fb7863bace3554e64",
    "x86_64": "55c7b73e9f0565b2646f48eb2abe7a576298795338aef5a4d3741ae25baed714",
}
VERSION = "dsh0.3.0-rc.5-node24.24.0-v7-agentphone2"
# PIN 对应源 ZIP 的原始条目 → (安装文件名, 解压字节 SHA-256)。
# 独立钉死这 10 个摘要，--verify 无需源 ZIP，也不会信任待验产物自报的摘要。
NATIVE_ARM64 = {
    "node": ("libnode.so",
        "112f8320a4f414579934dd01d77ac2bc0988ff97a429d1452fe67f651a5cf627"),
    "lib/libc++_shared.so": ("libc++_shared.so",
        "05bef9d3901910c3ff8ab450b03bc8b28383d363a2290f2f7b9aed7331ea6ff7"),
    "lib/libcares.so": ("libcares.so",
        "35a3dc973a830057bb24d37c3ebef04a8b7e807df7f5a24eede3e2b99d3dfd35"),
    "lib/libcrypto.so.4": ("libcrypto.so",
        "27a9916ac89b8dc5c1971d77a79675089571c3376db468f99c031b55d0293c69"),
    "lib/libicudata.so.79": ("libicudata.so",
        "2d400e6194396f33fef36e7e6f284b4b9cb70fbd87c027273415862bbb6bb2fe"),
    "lib/libicui18n.so.79": ("libicui18n.so",
        "1fa0fa1585efd24270bb45acf6a21978c985c43cd240279df47ad869f636b0c7"),
    "lib/libicuuc.so.79": ("libicuuc.so",
        "95c9532a159c1e1736ed84d7c075aa6edc447a39c231465c2d3c68fe83f1b10e"),
    "lib/libsqlite3.so": ("libsqlite3.so",
        "b558163958f52a8c7d698ff715ca4050830ee4d46a348518f26ccb20893adc2b"),
    "lib/libssl.so.4": ("libssl.so",
        "a0ec81f7b318a2713c9fc6ea90e23e58e1d18c79423a6a9f70cfc0f1eacb2c7a"),
    "lib/libz.so.1": ("libz.so",
        "df5e95e3ea1ffb8f2e0dcebfc43a6c0824b6aebec11752ad8f8764123e24f8a6"),
}
NATIVE_X64 = {
    "node": ("libnode.so",
        "cbd2b535460f974dde9037d3f865c206c7c50a6fa81b3c897de9e84e5be4496d"),
    "lib/libc++_shared.so": ("libc++_shared.so",
        "39faf2d59346e65a18980f207794fab2f1faff8a8de3f087b8319a181fa16fbd"),
    "lib/libcares.so": ("libcares.so",
        "cb6466ec3c79ac589953c1432ad4402430f7a19ac786d1a369342d1761a0628c"),
    "lib/libcrypto.so.4": ("libcrypto.so",
        "4fb3d724a5dcf06757fdc9e5e97dc29e305aae78d904d0aada80fcdcea81d250"),
    "lib/libicudata.so.79": ("libicudata.so",
        "310567b1ab4995e54c90d1b7d01f6ca434d77ecee64667f67d43cffe0513d03f"),
    "lib/libicui18n.so.79": ("libicui18n.so",
        "f20b68214156e22cbcbb934146613ba949aa3b37326f4156d2b7860bc773061e"),
    "lib/libicuuc.so.79": ("libicuuc.so",
        "2dc8ff09eeb70ef51dd1506f40850cf95ee65637a7a6e1f20607eb1bd0ff9235"),
    "lib/libsqlite3.so": ("libsqlite3.so",
        "f8a8dd4fc92457ab890adb546e78db62e26575b1e3f0a6cb2a71cbfc732906b5"),
    "lib/libssl.so.4": ("libssl.so",
        "094f9673f8770790d6e4dc95354943b2556d79e5a7a7f325fd7efdbfe4fedefa"),
    "lib/libz.so.1": ("libz.so",
        "9ac487f65c341194dd285b5cdb5464190552813800d78379953a45023d5b2a34"),
}
NATIVE_BY_ABI = {"arm64-v8a": NATIVE_ARM64, "x86_64": NATIVE_X64}
ENTRY = "node_modules/@deepseek-ai/dsh/lib/bin.js"
OLD_CA = "certs/ca-certificates.crt"
CA = "ca/ca-bundle.pem"
NOTICE = "licenses/AGENT-PHONE-ASSETS-NOTICE.txt"
UNRESOLVED = (
    "UNRESOLVED：Termux 打包体系与各包 Android 补丁（尤其 Node/ICU）许可归属本地无原文证据，"
    "二进制再分发义务未核，对外发版前须闭环。"
)
LICENSE = (
    "Node MIT 原文见 LICENSE-node.txt，dsh MIT 原文见 node_modules/@deepseek-ai/dsh/，"
    "闭包各包的 LICENSE/NOTICE 随 node_modules/ 保留，"
    "原生库许可及未决项见 licenses/，Mozilla CA 束来自 MPL-2.0 certdata。" + UNRESOLVED
)


def notice(source):
    return f"""agent-phone 随包运行时 {VERSION}
{source}

由 scripts/build-dsh-assets.py 离线重打包。将 {OLD_CA} 映射为 {CA}，
将 node 与 lib/ 原字节移入 jniLibs，加入 scripts/dsh-seed/ 下的种子和本说明，
统一 ZIP 顺序、时间和文件模式。

{LICENSE}
libc++ — Apache-2.0 WITH LLVM-exception，见 licenses/libcxx-license.txt
OpenSSL — Apache-2.0，见 licenses/openssl-apache-2.0.txt
c-ares — MIT，见 licenses/c-ares-copyright.txt
ICU — Unicode-3.0，见 licenses/icu-unicode-license.txt
SQLite — Public Domain，见 licenses/sqlite-public-domain.txt
zlib — zlib，见 licenses/zlib-copyright.txt
保留原闭包的 licenses/NOTICE.txt 和 licenses/MISSING-LICENSE-TEXTS.txt。
""".encode("utf-8")


def sha256(path):
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def source_zip(explicit, abi):
    candidates = [explicit] if explicit else [os.environ.get("DSH_RUNTIME_SOURCE_ZIP"), OLD_ZIP_BY_ABI[abi]]
    for candidate in candidates:
        if candidate:
            path = Path(candidate).expanduser()
            if path.is_file():
                return path
    raise ValueError(
        f"找不到旧容器 {abi} dsh-runtime.zip（{explicit or os.environ.get('DSH_RUNTIME_SOURCE_ZIP') or OLD_ZIP_BY_ABI[abi]}）。"
        "请用 --source-zip 或 "
        f"DSH_RUNTIME_SOURCE_ZIP 指定本地文件，默认路径 {OLD_ZIP_BY_ABI[abi]}，期望 SHA-256 {PIN_BY_ABI[abi]}"
    )


def valid_string(value):
    return isinstance(value, str) and value.strip() and all(ord(c) >= 32 for c in value)


def check_path(path):
    # 对齐 RuntimeManifestParser 的 UTF-16 长度、保留名和路径段检查。
    if not valid_string(path) or len(path.encode("utf-16-le")) > 2048 or "\\" in path or ":" in path:
        raise ValueError(f"非法资产路径 {path!r}")
    parts = path.split("/")
    if (len(parts) > 64 or parts[0] in ("COMPLETE", ".asset-manifest")
            or any(p in ("", ".", "..", ".lock") for p in parts)):
        raise ValueError(f"非法资产路径 {path!r}")


def check_member(info):
    # zipfile 会截断 NUL 之后的名字，因此同时检查原名。
    check_path(info.orig_filename)
    mode = info.external_attr >> 16
    if (info.orig_filename != info.filename or stat.S_IFMT(mode) not in (0, stat.S_IFREG)
            or info.external_attr & 0x10):
        raise ValueError(f"ZIP 含目录、符号链接或特殊文件 {info.orig_filename!r}")
    return mode


def executable(path, mode):
    return not path.startswith("seed/") and (bool(mode & 0o111) or path.endswith(".node"))


def check_web_patch(entries):
    path = "seed/profiles/web/cordis.patch.yml"
    if path not in entries or not isinstance(entries[path][0], bytes):
        raise ValueError(f"缺少种子文件 {path}")
    lines = entries[path][0].decode("utf-8").splitlines()
    if any(line.startswith("Authorization:") for line in lines):
        raise ValueError(f"{path} 的 Authorization 不能顶格书写")
    required = {
        "    - id: mcp-server-agent-phone",
        "        url: !!js process.env.MCP_ENDPOINT",
        "          Authorization: 'Bearer ${credential:MCP_TOKEN}'",
    }
    if not required.issubset(lines):
        raise ValueError(f"{path} 的 MCP 插件 id、url 或 Authorization 行缺失、内容或缩进不符")


def collect(archive, source):
    # 源文件只保存 ZipInfo，按目标路径排序后逐个读写。
    entries = {}

    def add(path, item, execute=False):
        check_path(path)
        if path in entries:
            raise ValueError(f"重复资产路径 {path!r}")
        entries[path] = (item, execute)

    for info in archive.infolist():
        mode = check_member(info)
        path = CA if info.filename == OLD_CA else info.filename
        add(path, info, executable(path, mode))
    if CA not in entries:
        raise ValueError(f"源包缺少 {OLD_CA} 或 {CA}")
    if SEED.is_symlink() or not SEED.is_dir():
        raise ValueError(f"种子目录无效 {SEED}")
    for file in SEED.rglob("*"):
        if file.is_symlink() or not (file.is_file() or file.is_dir()):
            raise ValueError(f"种子含符号链接或特殊文件 {file}")
        if file.is_file():
            add("seed/" + file.relative_to(SEED).as_posix(), file.read_bytes())
    check_web_patch(entries)
    add(NOTICE, notice(source))
    return entries


def native_dir(out, abi):
    # app/src/<flavor>/assets/dsh -> app/src/<flavor>/jniLibs/<abi>；
    # 其它自定义 --out-dir 产物保持隔离，不覆盖应用源集。
    resolved = out.resolve()
    if resolved.parent.name == "assets":
        return resolved.parent.parent / "jniLibs" / abi
    return out / "jniLibs" / abi


def verify_native(directory, abi, errors):
    if not directory.is_dir() or directory.is_symlink():
        errors.append(f"jniLibs 目录缺失或为符号链接 {directory}")
        return
    expected_names = {name for name, _ in NATIVE_BY_ABI[abi].values()}
    found_names = set()
    for item in directory.iterdir():
        if item.is_symlink() or not item.is_file():
            errors.append(f"jniLibs 含非普通文件 {item}")
        else:
            found_names.add(item.name)
    # libblackbox.so 是引擎原生库，与 dsh 原生库同目录随包，不属本清单。
    for name in sorted(found_names - expected_names - {"libblackbox.so"}):
        errors.append(f"jniLibs 多余文件 {directory / name}")
    for name in sorted(expected_names - found_names):
        errors.append(f"jniLibs 缺少文件 {directory / name}")
    for name, expected in NATIVE_BY_ABI[abi].values():
        file = directory / name
        if file.is_symlink() or not file.is_file():
            errors.append(f"缺少 jniLibs 普通文件 {file}")
            continue
        actual = sha256(file)
        if actual != expected:
            errors.append(f"{file} SHA-256 不符，期望 {expected}，实际 {actual}")


def pack(path, destination, native, source, abi):
    with zipfile.ZipFile(path) as original:
        entries = collect(original, source)
        native.mkdir()
        for member, (name, _) in NATIVE_BY_ABI[abi].items():
            if member not in entries:
                raise ValueError(f"源包缺少原生文件 {member}")
            item, _ = entries.pop(member)
            (native / name).write_bytes(original.read(item))
        with zipfile.ZipFile(destination, "w", allowZip64=False) as output:
            for name in sorted(entries):
                item, execute = entries[name]
                data = original.read(item) if isinstance(item, zipfile.ZipInfo) else item
                info = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
                info.create_system = 3
                info.external_attr = (0o100755 if execute else 0o100644) << 16
                output.writestr(info, data, compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)


PROVIDER = re.compile(r"node_modules/((?:@[^/]+/)?[^@/][^/]*)/package\.json")
PRESET = re.compile(r"node_modules/@deepseek-ai/dsh-web-app/presets/([^/]+)\.patch\.yml")
ROW = re.compile(r"^(\s*)-\s+(?:id|insert)\s*:")
DISABLED = re.compile(r"^\s*disabled:\s*(?:true|!!js)(?:\s|$)")
NAME = re.compile(r"^\s*name:\s*(.*)$")
PART = r"[a-zA-Z0-9~][a-zA-Z0-9._~-]*"
PACKAGE = re.compile(rf"((?:@{PART}/)?{PART})(?:/[a-zA-Z0-9._~-]+)*")


def plugin_rows(text):
    # 只解析此闭包的行式 patch。按缩进分隔插件，避免相邻和嵌套插件串用 disabled。
    stack = []
    for line in text.splitlines():
        match = ROW.match(line)
        if match:
            indent = len(match[1])
            while stack and stack[-1][0] >= indent:
                yield stack.pop()[1]
            stack.append((indent, []))
        elif stack:
            stack[-1][1].append(line)
    while stack:
        yield stack.pop()[1]


def preset_references(preset, data, skipped):
    references = set()
    for row in plugin_rows(data.decode("utf-8")):
        if any(DISABLED.match(line) for line in row):
            continue
        for line in row:
            name = NAME.match(line)
            if not name:
                continue
            value = re.split(r"\s+#", name[1], maxsplit=1)[0].strip()
            if len(value) >= 2 and value[0] in ("'", '"') and value[0] == value[-1]:
                value = value[1:-1]
            match = PACKAGE.fullmatch(value)
            if match:
                references.add(match[1])
            else:
                skipped.append(f"{preset} {value!r}")
    return sorted(references)


PEM = re.compile(br"-----BEGIN CERTIFICATE-----\s+[A-Za-z0-9+/=\s]+-----END CERTIFICATE-----")


def inspect_zip(path, errors):
    # 组装和 --verify 都从落盘的 ZIP 推导清单，逐项核对实际字节。
    files, executables, presets, skipped = [], [], [], []
    provides, seen = set(), set()
    certificates = 0
    with zipfile.ZipFile(path) as archive:
        for info in archive.infolist():
            name = info.filename
            try:
                mode = check_member(info)
                if name in seen:
                    raise ValueError("ZIP 路径重复")
                seen.add(name)
                data = archive.read(info)
                files.append(dict(path=name, size=len(data), sha256=hashlib.sha256(data).hexdigest()))
                if mode & 0o111:
                    executables.append(name)
                if name == CA:
                    certificates = len(PEM.findall(data))
                provider = PROVIDER.fullmatch(name)
                if provider:
                    provides.add(provider[1])
                preset = PRESET.fullmatch(name)
                if preset:
                    refs = preset_references(preset[1], data, skipped)
                    presets.append(dict(name=preset[1], references=refs))
            except (ValueError, RuntimeError, zipfile.BadZipFile, zlib.error, EOFError) as exc:
                errors.append(f"{name!r} {exc}")
    if certificates == 0:
        errors.append(f"{CA} 未找到 PEM 证书块")
    print(f"跳过的 preset name 共 {len(skipped)} 项")
    for item in skipped:
        print(f"  {item}")
    files.sort(key=lambda item: item["path"])
    presets.sort(key=lambda item: item["name"])
    return dict(files=files, executables=sorted(executables), provides=sorted(provides), presets=presets)


def unique_object(pairs):
    obj = {}
    for key, value in pairs:
        if key in obj:
            raise ValueError(f"清单字段重复 {key!r}")
        obj[key] = value
    return obj


def fields(obj, keys, where):
    if not isinstance(obj, dict) or set(obj) != set(keys):
        raise ValueError(f"{where} 必须且只能包含 {', '.join(keys)}")


def strings(values, where):
    if not isinstance(values, list) or not all(valid_string(item) for item in values):
        raise ValueError(f"{where} 必须是非空字符串的数组")


def validate(manifest, abi, errors):
    header = ("version", "abi", "source", "license", "nodePath", "entryPath")
    fields(manifest, header + ("files", "executables", "provides", "presets"), "manifest")
    for key in header:
        if not valid_string(manifest[key]):
            raise ValueError(f"清单字段 {key} 无效")
    for key, expected in (("version", VERSION), ("abi", abi), ("nodePath", NATIVE_BY_ABI[abi]["node"][0]), ("entryPath", ENTRY)):
        if manifest[key] != expected:
            errors.append(f"{key} 不符，期望 {expected}，实际 {manifest[key]}")
    if not isinstance(manifest["files"], list) or not isinstance(manifest["presets"], list):
        raise ValueError("files 和 presets 必须为数组")
    paths = set()
    for item in manifest["files"]:
        fields(item, ("path", "size", "sha256"), "files[]")
        path = item["path"]
        check_path(path)
        if path.split("/")[0] in ("node", "lib", "libnode.so"):
            errors.append(f"清单不应包含随 jniLibs 安装的文件 {path}")
        if path in paths:
            errors.append(f"清单文件路径重复 {path}")
        paths.add(path)
        if type(item["size"]) is not int or not 0 <= item["size"] < 2**63:
            errors.append(f"{path} 大小无效")
        if not isinstance(item["sha256"], str) or not re.fullmatch(r"[0-9a-fA-F]{64}", item["sha256"]):
            errors.append(f"{path} SHA-256 无效")
    strings(manifest["executables"], "executables")
    required = {manifest["entryPath"], CA, *manifest["executables"]}
    for path in sorted(required - paths):
        errors.append(f"清单缺少必需文件 {path}")
    strings(manifest["provides"], "provides")
    provided = set(manifest["provides"])
    for preset in manifest["presets"]:
        fields(preset, ("name", "references"), "presets[]")
        if not valid_string(preset["name"]):
            raise ValueError("preset 名无效")
        strings(preset["references"], "references")
        for missing in sorted(set(preset["references"]) - provided):
            errors.append(f"preset 缺少引用 {preset['name']} → {missing}")


def compare_names(label, declared, actual, errors):
    expected, found = set(declared), set(actual)
    if declared != sorted(expected):
        errors.append(f"清单 {label} 有重复项或未排序")
    for name in sorted(expected - found):
        errors.append(f"清单 {label} 多出 {name}")
    for name in sorted(found - expected):
        errors.append(f"清单 {label} 缺少 {name}")


def compare(manifest, actual, errors):
    declared = {item["path"]: item for item in manifest["files"]}
    if list(declared) != sorted(declared):
        errors.append("清单 files 未按路径排序")
    for item in actual["files"]:
        name = item["path"]
        expected = declared.pop(name, None)
        if expected is None:
            errors.append(f"ZIP 多余文件 {name}")
            continue
        for key in ("size", "sha256"):
            if item[key] != expected[key]:
                errors.append(f"{name} {key} 不符，期望 {expected[key]}，实际 {item[key]}")
    for name in sorted(declared):
        errors.append(f"ZIP 缺少文件 {name}")
    for key in ("executables", "provides"):
        compare_names(key, manifest[key], actual[key], errors)
    presets = {p["name"]: p["references"] for p in actual["presets"]}
    compare_names("presets", [p["name"] for p in manifest["presets"]], list(presets), errors)
    for preset in manifest["presets"]:
        name = preset["name"]
        if name in presets:
            compare_names(f"preset {name} 引用", preset["references"], presets[name], errors)


def check_errors(errors):
    if errors:
        raise ValueError("\n".join(errors))


def summary(directory, manifest):
    runtime = directory / "runtime.zip"
    print(f"来源 {manifest['source']}")
    print(f"runtime.zip {runtime.stat().st_size:,} B，SHA-256 {sha256(runtime)}")
    print(f"条目 {len(manifest['files']):,}，展开 {sum(f['size'] for f in manifest['files']):,} B，"
          f"manifest.json {(directory / 'manifest.json').stat().st_size:,} B")
    print("，".join(f"{key} {len(manifest[key])}" for key in ("executables", "provides", "presets")))
    native = native_dir(directory, manifest["abi"])
    native_map = NATIVE_BY_ABI[manifest["abi"]]
    print(f"{native} 共 {len(native_map)} 个原生文件，"
          f"{sum((native / name).stat().st_size for name, _ in native_map.values()):,} B")
    for name, _ in native_map.values():
        file = native / name
        print(f"  {name} {file.stat().st_size:,} B，SHA-256 {sha256(file)}")


def build(args):
    path = source_zip(args.source_zip, args.abi)
    digest = sha256(path)
    pin = PIN_BY_ABI[args.abi]
    if digest != pin and not args.allow_unpinned:
        raise ValueError(f"源 ZIP SHA-256 不符，期望 {pin}，实际 {digest}")
    origin = f"旧容器 {args.abi} 闭包 {OLD_ZIP_BY_ABI[args.abi]}"
    if digest != pin:
        origin = f"未钉死的替代源包（原来源 {origin}）"
    source = (f"{origin}，{path.stat().st_size:,} B，SHA-256 {digest}，"
              f"由 scripts/build-dsh-assets.py 组装。{UNRESOLVED}")
    out = args.out_dir
    out.mkdir(parents=True, exist_ok=True)
    # 缺边或解压校验失败时保留上一次产物。
    with tempfile.TemporaryDirectory(dir=out) as tmp:
        runtime = Path(tmp) / "runtime.zip"
        document = Path(tmp) / "manifest.json"
        native = Path(tmp) / "native"
        pack(path, runtime, native, source, args.abi)
        errors = []
        verify_native(native, args.abi, errors)
        manifest = dict(version=VERSION, abi=args.abi, source=source, license=LICENSE,
                        nodePath=NATIVE_BY_ABI[args.abi]["node"][0], entryPath=ENTRY, **inspect_zip(runtime, errors))
        validate(manifest, args.abi, errors)
        check_errors(errors)
        with document.open("w", encoding="utf-8", newline="\n") as stream:
            json.dump(manifest, stream, ensure_ascii=False, indent=1)
            stream.write("\n")
        installed = native_dir(out, args.abi)
        installed.mkdir(parents=True, exist_ok=True)
        for name, _ in NATIVE_BY_ABI[args.abi].values():
            (native / name).replace(installed / name)
        runtime.replace(out / runtime.name)
        document.replace(out / document.name)
    summary(out, manifest)


def verify(args):
    out = args.out_dir
    with (out / "manifest.json").open(encoding="utf-8") as stream:
        manifest = json.load(stream, object_pairs_hook=unique_object)
    errors = []
    validate(manifest, args.abi, errors)
    verify_native(native_dir(out, args.abi), args.abi, errors)
    actual = inspect_zip(out / "runtime.zip", errors)
    compare(manifest, actual, errors)
    check_errors(errors)
    summary(out, manifest)
    print("随包运行时校验通过")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source-zip", type=Path, help="本地旧容器 dsh-runtime.zip")
    parser.add_argument("--abi", choices=sorted(NATIVE_BY_ABI), default="arm64-v8a", help="钉死闭包 ABI（arm64 真机 / x86_64 模拟器）")
    parser.add_argument("--out-dir", type=Path, default=OUT, help="产物目录，默认 app/src/arm64/assets/dsh")
    parser.add_argument("--verify", action="store_true", help="复核 ZIP、清单和 jniLibs，不写文件")
    parser.add_argument("--allow-unpinned", action="store_true", help="仅跳过源 ZIP 摘要检查，仍核对原生文件摘要")
    args = parser.parse_args()
    try:
        if args.verify:
            verify(args)
        else:
            build(args)
    except (ValueError, OSError, RuntimeError, zipfile.BadZipFile, zipfile.LargeZipFile, zlib.error, EOFError) as exc:
        sys.exit(f"dsh 资产错误：{exc}")


if __name__ == "__main__":
    main()
