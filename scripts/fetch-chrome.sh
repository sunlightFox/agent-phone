#!/usr/bin/env bash
set -euo pipefail

# 来源为 AndroidAPKs 第三方镜像。Chrome 是专有软件，正式分发前须审查许可或取得授权。
# 更新版本时须重新核验版本、包名、签名和 ABI，并同步更新 manifest.json 的核验值。
repo_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
asset_dir="$repo_dir/app/src/main/assets/preinstalled/chrome"
tmp="$asset_dir/base.apk.tmp"

expected=$(python3 - "$asset_dir/manifest.json" <<'PY'
import json
import re
import sys

with open(sys.argv[1], encoding="utf-8") as manifest:
    sha256 = json.load(manifest).get("sha256")
if not isinstance(sha256, str) or re.fullmatch(r"[0-9a-f]{64}", sha256) is None:
    sys.exit("Chrome manifest.json 的 sha256 无效")
print(sha256)
PY
)

curl_options=(--fail --silent --show-error --location --globoff --proto '=https' --proto-redir '=https')
page=$(curl "${curl_options[@]}" --url 'https://google-chrome.androidapks.com/download/')
# 签名链接会过期，每次从下载页提取，并还原 HTML 转义的查询参数。
if ! links=$(grep -Eo "https://dl\.androidapksfree\.net/[^[:space:]\"'<>]+" <<< "$page"); then
    printf '%s\n' '下载页未找到 dl.androidapksfree.net 签名链接。' >&2
    exit 1
fi
download_url=$(python3 -c 'import html, sys; print(html.unescape(sys.argv[1]))' "${links%%$'\n'*}")

trap 'rm -f -- "$tmp"' EXIT
curl "${curl_options[@]}" --output "$tmp" --url "$download_url"
actual=$(python3 - "$tmp" <<'PY'
import hashlib
import sys

sha256 = hashlib.sha256()
with open(sys.argv[1], "rb") as apk:
    for chunk in iter(lambda: apk.read(1024 * 1024), b""):
        sha256.update(chunk)
print(sha256.hexdigest())
PY
)
if [[ "$actual" != "$expected" ]]; then
    printf 'Chrome APK SHA-256 与清单不符。\n期望 %s\n实际 %s\n' "$expected" "$actual" >&2
    exit 1
fi

mv -f -- "$tmp" "$asset_dir/base.apk"
printf 'Chrome APK 已校验并保存到 %s\n' "$asset_dir/base.apk"
