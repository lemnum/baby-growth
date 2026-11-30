# ohosApp — HarmonyOS 宿主工程

Kuikly 页面的鸿蒙宿主。业务页面写在 `common/shared`（Kotlin），本目录只是原生壳：
ArkTS 页面 + NAPI 桥接 + CMake。

## 当前状态

| 环节 | 状态 | 说明 |
|---|---|---|
| Kotlin → `libshared.so` | ✅ 已验证 | Windows 上真编真链，AArch64 ELF，导出 `libshared_symbols()` |
| 宿主 NAPI `libkuikly_entry.so` | ✅ 已验证 | 用 OHOS SDK clang 编译 + 链接通过，NEEDED 为 libkuikly / libshared / libace_napi.z |
| hvigor 打包 `.hap` | ⛔ 未验证 | 需 DevEco Studio 的 hvigor + ohpm，本机没有 |
| 真机 / 模拟器运行 | ⛔ 未验证 | 需 DevEco + 华为账号签名 |

**结论**：Kotlin 与 C++ 两侧都真跑过；ArkTS 层与打包流程是按官方文档实现的，
需要在 DevEco 里 Build 一次才能确认。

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
