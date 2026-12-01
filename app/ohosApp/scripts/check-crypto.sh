#!/usr/bin/env bash
# 检查本机透明加密客户端是否会让 ArkTS 编译链失效
#
# 背景：本机装了全局透明加密客户端，`.ts` / `.d.ts` / `.h` 按扩展名加密。
#   node 写入 48 字节 `.ts`，磁盘上会是 1024 字节密文（包头 18 1b 03 1a ...）。
#   ArkTS 链：ets-loader(node) 写 `x.ts` → 落盘被加密 → es2abc.exe 读。若 es2abc 没有
#   解密权限就会报 "第 1 行第 2 列" 语法错误。所以真正要验的是 **es2abc 能否读到明文**，
#   而不是当前 shell 能否读到明文（bash 永远读不到密文，属正常）。
#
# 用法：./scripts/check-crypto.sh

set -u

RED=$'\033[31m'; GREEN=$'\033[32m'; YELLOW=$'\033[33m'; NC=$'\033[0m'
ok=0; fail=0
report() { if [ "$1" = 0 ]; then echo "  ${GREEN}[PASS]${NC} $2"; ok=$((ok+1)); else echo "  ${RED}[FAIL]${NC} $2"; fail=$((fail+1)); fi; }

SDK="${OHOS_BASE_SDK_HOME:-C:/ohsdk/sdk}"
ES2ABC="$SDK/18/ets/build-tools/ets-loader/bin/ark/build-win/bin/es2abc.exe"
H="$SDK/18/native/sysroot/usr/include/napi/native_api.h"

WORK="/tmp/crypto-check.$$"
rm -rf "$WORK"; mkdir -p "$WORK"

echo "== 1. es2abc 能否解密读取 node 写出的 .ts（决定 CompileArkTS 成败）=="
if [ ! -x "$ES2ABC" ]; then
  report 1 "找不到 es2abc.exe：$ES2ABC"
else
  SRC='function add(a: number, b: number): number { return a + b; }'
  node -e "require('fs').writeFileSync(process.argv[1], process.argv[2])" "$WORK/probe.ts" "$SRC" 2>/dev/null
  disk=$(stat -c%s "$WORK/probe.ts" 2>/dev/null || echo -1)
  out=$("$ES2ABC" "$WORK/probe.ts" --output "$WORK/probe.abc" 2>&1)
  rc=$?
  abc=$(stat -c%s "$WORK/probe.abc" 2>/dev/null || echo 0)
  if [ "$rc" = 0 ] && [ "$abc" -gt 100 ]; then
    report 0 "es2abc 编译通过（落盘 ${disk}B，解出 ${abc}B abc）"
  else
    report 1 "es2abc 编译失败（落盘 ${disk}B）—— es2abc.exe 需要加入解密白名单"
    echo "$out" | head -5 | sed 's/^/         /'
  fi
fi

echo "== 2. 写入侧是否仍被加密（仅提示，不阻塞构建）=="
node -e "require('fs').writeFileSync(process.argv[1], 'X'.repeat(40))" "$WORK/w.ts" 2>/dev/null
d=$(stat -c%s "$WORK/w.ts" 2>/dev/null || echo -1)
if [ "$d" = 40 ]; then
  echo "  ${GREEN}[INFO]${NC} .ts 落盘为明文（node.exe 已不在加密进程列表）"
else
  echo "  ${YELLOW}[INFO]${NC} .ts 落盘 ${d}B，仍被加密 —— 只要 es2abc 能解密就不影响构建"
fi

echo "== 3. SDK 头文件是否明文（影响 native 编译）=="
if [ -f "$H" ] && head -c 2 "$H" | grep -q "/\*"; then
  report 0 "native_api.h 明文"
else
  report 1 "native_api.h 不是明文 —— clang.exe 需要加白名单"
fi

rm -rf "$WORK" 2>/dev/null

echo
echo "== 结果：PASS $ok / FAIL $fail =="
if [ "$fail" -eq 0 ]; then
  echo "工具链已就绪，可以执行：./scripts/assemble-hap-cli.sh debug"
else
  cat <<'EOF'
需要加入解密白名单的进程（按优先级）：
  1. es2abc.exe        C:\ohsdk\sdk\18\ets\build-tools\ets-loader\bin\ark\build-win\bin\
  2. merge_abc.exe     同上目录
  3. node.exe          C:\Users\fcp2k\.workbuddy\binaries\node\versions\22.22.2-6\
  4. es2abc.exe        C:\ohsdk\sdk\18\js\build-tools\ace-loader\bin\ark\build-win\bin\
  5. clang.exe / clang++.exe / ld.lld.exe   C:\ohsdk\sdk\18\native\llvm\bin\
  6. cmake.exe / ninja.exe                  C:\ohsdk\sdk\18\native\build-tools\cmake\bin\
  7. restool.exe / syscap_tool.exe          C:\ohsdk\sdk\18\toolchains\
  8. java.exe          C:\Program Files\Java\jdk-21.0.9\bin\
  9. git.exe           防止把密文提交进仓库
EOF
fi
exit "$fail"
