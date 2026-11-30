/*
 * Kuikly 鸿蒙宿主的 NAPI 入口。
 *
 * 职责只有一件事：把 ArkTS 侧的 initKuikly() 转发到 Kotlin 侧
 * （libshared.so 导出的 C 函数），从而完成 Kuikly 运行时与页面路由的初始化。
 *
 * 与官方 demo 相比刻意做了裁剪：demo 里的图片/字体/emoji 适配器是演示用的，
 * 本项目暂时不需要，等真正接入相册图片时再按需添加。
 *
 * libshared_api.h 与 libshared.so 由 `./gradlew -c settings.ohos.gradle.kts
 * :common:shared:copyOhosArtifacts` 从 Kotlin 构建产物拷贝过来。
 */

#include "napi/native_api.h"
#include "thirdparty/biz_entry/libshared_api.h"

static napi_value InitKuikly(napi_env env, napi_callback_info info) {
    // libshared_symbols() 是 Kotlin/Native 生成的 C 入口表
    auto api = libshared_symbols();
    int handler = api->kotlin.root.initKuikly();
    napi_value result;
    napi_create_int32(env, handler, &result);
    return result;
}

EXTERN_C_START
static napi_value Init(napi_env env, napi_value exports) {
    napi_property_descriptor desc[] = {
        {"initKuikly", nullptr, InitKuikly, nullptr, nullptr, nullptr, napi_default, nullptr},
    };
    napi_define_properties(env, exports, sizeof(desc) / sizeof(desc[0]), desc);
    return exports;
}
EXTERN_C_END

static napi_module kuikly_entry_module = {
    .nm_version = 1,
    .nm_flags = 0,
    .nm_filename = nullptr,
    .nm_register_func = Init,
    .nm_modname = "kuikly_entry",
    .nm_priv = static_cast<void *>(0),
    .reserved = {0},
};

extern "C" __attribute__((constructor)) void RegisterKuiklyEntryModule(void) {
    napi_module_register(&kuikly_entry_module);
}
