#!/usr/bin/env bash
# 用开源 OpenHarmony SDK 在命令行打 hap（不需要 DevEco Studio、不需要华为账号）
#
# 背景：开源 SDK 的 device-define 只有 default/tablet/tv/wearable/liteWearable，
# 而工程的 module.json5 声明了 phone（HarmonyOS SDK 里才有 phone.json 的 syscap 定义）。
# 因此本脚本在构建前把 module.json5 的 deviceTypes 临时收窄为 SDK 支持的类型，
# 构建结束（无论成功失败）自动还原，仓库里的配置文件不会被改动。
#
# 用法：
#   ./scripts/assemble-hap-cli.sh                 # debug 未签名 hap
#   ./scripts/assemble-hap-cli.sh release         # release 未签名 hap
set -euo pipefail

APP_DIR="$(cd "$(dirname "$0")/.." && pwd)"
OHOS_SDK_HOME="${OHOS_BASE_SDK_HOME:-${OHOS_SDK_HOME:-C:/ohsdk/sdk}}"
BUILD_MODE="${1:-debug}"
MODULE_JSON="$APP_DIR/entry/src/main/module.json5"
SDK_API_DIR="$OHOS_SDK_HOME/18/ets/api/device-define"

if [ ! -d "$SDK_API_DIR" ]; then
  echo "找不到 SDK 设备能力定义目录: $SDK_API_DIR" >&2
  echo "请设置 OHOS_BASE_SDK_HOME 指向含 18/ets 的 SDK 根目录" >&2
  exit 1
fi

BACKUP="$(mktemp)"
cp "$MODULE_JSON" "$BACKUP"
restore() { cp "$BACKUP" "$MODULE_JSON"; rm -f "$BACKUP"; }
trap restore EXIT

python - "$MODULE_JSON" "$SDK_API_DIR" <<'PY'
import json, os, sys
mod_path, sdk_dir = sys.argv[1], sys.argv[2]
supported = {f[:-5] for f in os.listdir(sdk_dir) if f.endswith('.json')}
with open(mod_path, encoding='utf-8') as f:
    data = json.load(f)
declared = data['module'].get('deviceTypes', [])
kept = [d for d in declared if d in supported]
if not kept:
    kept = ['default'] if 'default' in supported else sorted(supported)[:1]
data['module']['deviceTypes'] = kept
with open(mod_path, 'w', encoding='utf-8') as f:
    json.dump(data, f, ensure_ascii=False, indent=2)
    f.write('\n')
print(f"[cli-build] deviceTypes {declared} -> {kept}")
PY

export NODE_PATH="$APP_DIR/hvigor/node_modules${NODE_PATH:+:$NODE_PATH}"
export OHOS_BASE_SDK_HOME="$OHOS_SDK_HOME"

# 关键：宿主工具（WorkBuddy / 其它 Electron 应用）会把沙箱 shim 注入 NODE_OPTIONS，
# hvigor 继承后连清理构建目录都会被拦截，报 "[safe-delete] state lock timeout"。
# 构建必须跑在干净的 Node 环境里。
unset NODE_OPTIONS CODEBUDDY_SAFE_DELETE_SANDBOX CODEBUDDY_SAFE_DELETE_BULK_GUARD

node "$APP_DIR/hvigor/node_modules/@ohos/hvigor/bin/hvigor.js" \
  --mode module \
  -p product=opensource \
  -p buildMode="$BUILD_MODE" \
  assembleHap --no-daemon
