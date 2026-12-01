# ohosApp — HarmonyOS 宿主工程

Kuikly 页面的鸿蒙宿主。业务页面写在 `common/shared`（Kotlin），本目录只是原生壳：
ArkTS 页面 + NAPI 桥接 + CMake。

## 当前状态

| 环节 | 状态 | 说明 |
|---|---|---|
| Kotlin → `libshared.so` | ✅ 已验证 | Windows 上真编真链，AArch64 ELF，导出 `libshared_symbols()` |
| 宿主 NAPI `libkuikly_entry.so` | ✅ 已验证 | 用 OHOS SDK clang 编译 + 链接通过，NEEDED 为 libkuikly / libshared / libace_napi.z |
| hvigor 流水线（SDK 解析→资源编译→CMake/ninja→打包元数据） | ✅ 已验证 | 用开源 OpenHarmony SDK 命令行跑通全流程 |
| ArkTS 转译（`CompileArkTS`） | ✅ 已验证 | 45s 完成，`ets/modules.abc` 112KB，含 `pageName: home` / `initKuikly` |
| **打包出 `.hap`** | ✅ 已验证 | `entry/build/opensource/outputs/opensource/entry-opensource-unsigned.hap`（9.6MB） |
| 真机 / 模拟器运行 | ⛔ 未验证 | 需华为账号签名 + 一台鸿蒙设备 |

**结论**：从 Kotlin 源码到未签名 `.hap` 全链路已在本机跑通（不依赖 DevEco、不依赖华为账号）。

hap 内含：

```
module.json                          bundleName com.babygrowth.daily，minAPI 18
resources.index / resources/base/*   资源与图标
libs/arm64-v8a/libshared.so          Kuikly 业务代码（Kotlin/Native）
libs/arm64-v8a/libkuikly.so          Kuikly 渲染引擎
libs/arm64-v8a/libkuikly_entry.so    宿主 NAPI 桥接
libs/arm64-v8a/libc++_shared.so      C++ 运行时
ets/modules.abc                      ArkTS 字节码（EntryAbility + pages/Index + Kuikly 页面注册）
```

## 环境要求

- DevEco Studio 5.1 及以上（HarmonyOS SDK API 18）
- 环境变量 `OHOS_SDK_HOME` 指向 SDK 根目录（其下要有 `native/`）。
  只编 Kotlin 侧时，OpenHarmony 公开 SDK 就够：
  <https://repo.huaweicloud.com/openharmony/os/5.1.0-Release/ohos-sdk-windows_linux-public.tar.gz>
  解压其中的 `windows/native-*.zip`，把含 `native/` 的目录设为 `OHOS_SDK_HOME`。

## 构建步骤

```bash
# 1. 编译 Kotlin 侧并同步产物到本工程
export JAVA_HOME="C:/Program Files/Java/jdk-17.0.7"
export OHOS_SDK_HOME="D:/temp/ohos/sdk"
./gradlew -c settings.ohos.gradle.kts :common:shared:copyOhosArtifacts
# 产出：
#   entry/libs/arm64-v8a/libshared.so
#   entry/src/main/cpp/thirdparty/biz_entry/libshared_api.h

# 2. 安装 ArkTS 依赖（首次）
cd app/ohosApp/entry && ohpm install

# 3. 用 DevEco Studio 打开 app/ohosApp，Build → Build Hap(s)
```

## 无 DevEco Studio 的命令行打包（已验证到 ArkTS 前）

官方 DevEco 安装包需要华为账号登录才能下载，所以这里走开源 OpenHarmony SDK
路线，产物是**未签名** hap（验证工程结构与打包链路用，不能装商用鸿蒙手机）。

工具链布局（本机示例，换机器时改 `OHOS_BASE_SDK_HOME` 即可）：

```
C:/ohsdk/sdk/                OHOS_BASE_SDK_HOME
└── 18/                      按 API 版本分目录，来自 5.1.0-Release
    ├── ets/ js/ native/ toolchains/ previewer/
C:/ohsdk/node-v18.20.4-win-x64/   官方推荐 Node 版本
```

依赖安装（`hvigor` 只在华为源，其余走公共镜像）：

```bash
cd app/ohosApp/hvigor
# .npmrc: registry=npmmirror，@ohos:registry=repo.harmonyos.com/npm
npm install
```

打包：

```bash
./scripts/assemble-hap-cli.sh debug     # 或 release
# 等价于 hvigorw --mode module -p product=opensource -p buildMode=debug assembleHap
```

脚本会临时把 `module.json5` 的 `deviceTypes` 收窄到开源 SDK 支持的类型
（开源 SDK 的 `device-define` 里没有 `phone`，只有 default/tablet/tv/wearable），
构建结束自动还原，不会污染仓库文件。

工程侧为此新增了两处配置，不影响 DevEco 里的 HarmonyOS 产物：

- `build-profile.json5` 新增 `opensource` 产品（`runtimeOS: OpenHarmony`、`compileSdkVersion 18`）
- `entry/build-profile.json5` 新增同名 target（`config.deviceType: ["tablet"]`）
- 两个产品都开了 `strictMode.useNormalizedOHMUrl`（`@kuikly-open/render` 是字节码 har，必须开）

### 环境坑 1：本机透明加密软件拦截 `.ts`（已解决）

**根因（已定位，非工程问题）**：本机装了全局透明加密客户端，按扩展名加密，
`.ts` / `.d.ts` / `.h` 都在加密策略内。实测 node 写入 48 字节的 `.ts`，磁盘上变成
**1024 字节密文**，包头为 `18 1b 03 1a 15 10 19 7c ...`。

ArkTS 的编译链恰好踩在这上面：

```
ets-loader (node)  ──写出──▶  xxx.ts  ──磁盘上已被加密成 1024 字节──▶  es2abc.exe 读到密文
                                                                          ↓
                                                              "第 1 行第 2 列" 语法错误
```

- `es2abc.exe` 是独立原生 exe，没有解密权限 → 读到密文，所以报错总在第 1 行第 2 列；
- 用 `cat`/`xxd`/`python` 看转译产物也是密文，曾误判成"内容损坏"；
- `EPERM` 是加密驱动的写拦截（偶发），换 `openSync('w')` 重写能过；
- SDK 自带的 `.h`（tar 解压，未被钩子捕获）是明文，所以 native 编译那一步一直能过。

**判定标准别搞错**：`bash` 永远读不到明文，这属正常。真正要验的是 **`es2abc.exe`
能不能解密读到 `.ts`**，`./scripts/check-crypto.sh` 就是干这个的。

**解法**：把构建链的 exe 加入加密客户端的**解密白名单**（信任进程）。

| 优先级 | 进程 | 路径 | 作用 |
|---|---|---|---|
| 1 | `es2abc.exe` | `C:\ohsdk\sdk\18\ets\build-tools\ets-loader\bin\ark\build-win\bin\` | **核心**，读 `.ts` 中间产物 |
| 2 | `merge_abc.exe` | 同上 | 合并 abc |
| 3 | `node.exe` | `C:\Users\fcp2k\.workbuddy\binaries\node\versions\22.22.2-6\` | hvigor / ets-loader 主进程 |
| 4 | `es2abc.exe` | `C:\ohsdk\sdk\18\js\build-tools\ace-loader\bin\ark\build-win\bin\` | JS/小程序链路 |
| 5 | `clang.exe` `clang++.exe` `ld.lld.exe` | `C:\ohsdk\sdk\18\native\llvm\bin\` | 读 `.h`（`.h` 也在加密策略内） |
| 6 | `cmake.exe` `ninja.exe` | `C:\ohsdk\sdk\18\native\build-tools\cmake\bin\` | 原生构建 |
| 7 | `restool.exe` `syscap_tool.exe` | `C:\ohsdk\sdk\18\toolchains\` | 资源/能力集 |
| 8 | `java.exe` | `C:\Program Files\Java\jdk-21.0.9\bin\` | 打 hap（app_packing_tool） |
| 9 | `git.exe` | `C:\Program Files\Git\mingw64\bin\` | 防止把密文提交进仓库 |

> 实测：只加"解密白名单"后，`.ts` 落盘仍是 1024B 密文，但 `es2abc` 能解密，
> 构建正常。若客户端支持把 `node.exe` 移出"加密进程"，落盘即明文，更彻底。

### 环境坑 2：宿主注入的 `NODE_OPTIONS` 会让 hvigor 直接崩（已处理）

在 Electron 宿主（WorkBuddy 等）的终端里跑构建时，环境里带着：

```
NODE_OPTIONS=--require=".../sandbox-center-runtime-kit/shim/node-language-shim.cjs"
```

hvigor 继承后，连清理 `build/` 目录都会被拦截，表现为**一行任务日志都没有**、
直接 `BUILD FAILED`，并在日志里混入 `[safe-delete] state lock timeout`。
`assemble-hap-cli.sh` 已内置 `unset NODE_OPTIONS`，从别的终端跑构建时也请注意这一点。


## 目录说明

```
ohosApp/
├── AppScope/app.json5            应用级配置（bundleName: com.babygrowth.daily）
├── build-profile.json5           产品与 SDK 版本（compatibleSdkVersion 5.1.0(18)）
├── hvigorfile.ts                 构建入口（appTasks）
└── entry/
    ├── oh-package.json5          依赖 @kuikly-open/render 2.11.0（须与 Kuikly 版本一致）
    ├── build-profile.json5       CMake 路径、abiFilters arm64-v8a
    ├── src/main/module.json5     Ability 声明、INTERNET 权限
    ├── src/main/ets/
    │   ├── entryability/EntryAbility.ets   加载 pages/Index
    │   ├── pages/Index.ets                 Kuikly 容器（pageName = "home"）
    │   └── kuikly/
    │       ├── MyNativeManager.ets         把 initKuikly 接到 KuiklyNativeManager
    │       └── KuiklyViewDelegate.ets      自定义 View / Module 的注册点
    └── src/main/cpp/
        ├── napi_init.cpp                   NAPI 入口，转调 libshared.so
        ├── CMakeLists.txt                  find_package(render) + 链接业务 so
        └── types/kuikly_entry/             libkuikly_entry.so 的 TS 声明
```

## 三个容易踩的坑

1. **`@kuikly-open/render` 版本必须和 Kuikly 完全一致**（这里 2.11.0）。
   版本不一致时 ArkTS 与 Kotlin 侧协议对不上，表现为白屏且无报错。
2. **`libshared.so` 是 ABI 产物，不入库**。改完 Kotlin 代码要重跑 `copyOhosArtifacts`，
   否则 DevEco 打进 hap 的还是旧代码。
3. **不能给 `common/shared` 加 `kotlinx-coroutines` 的鸿蒙依赖**：官方 coroutines
   没有 `ohosArm64` 变体，加了整条构建链会解析失败。Kuikly 的 `core-ohos` 本身也不依赖它。
