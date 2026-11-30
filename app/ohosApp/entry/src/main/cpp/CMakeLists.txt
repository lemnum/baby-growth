# 鸿蒙宿主的原生构建脚本。
#
# find_package(render) 来自 ohpm 包 @kuikly-open/render —— 它在
# entry/oh_modules 下自带 CMake 配置，所以必须先 `ohpm install` 再编译。
cmake_minimum_required(VERSION 3.4.1)
project(kuikly_entry)

set(KUIKLY_ENTRY_ROOT_PATH ${CMAKE_CURRENT_SOURCE_DIR})
set(CMAKE_CXX_STANDARD 17)

if(EXISTS ${PACKAGE_FIND_FILE})
    include(${PACKAGE_FIND_FILE})
    find_package(render REQUIRED CONFIG)
else()
    message(FATAL_ERROR "PACKAGE_FIND_FILE not found. 请先在 entry 目录执行 ohpm install")
endif()

add_library(kuikly_entry SHARED napi_init.cpp)

# libshared_api.h 由 Kotlin 构建产物拷贝到 thirdparty/biz_entry 下
include_directories(${KUIKLY_ENTRY_ROOT_PATH}
                    ${KUIKLY_ENTRY_ROOT_PATH}/thirdparty/biz_entry)

add_library(kuikly_render ALIAS render::kuikly)

# 业务 so：由 :common:shared 的 ohosArm64 构建产出，再拷到 entry/libs/<arch>/
add_library(kuikly_shared SHARED IMPORTED)
set_target_properties(kuikly_shared
    PROPERTIES
    IMPORTED_LOCATION ${KUIKLY_ENTRY_ROOT_PATH}/../../../libs/${OHOS_ARCH}/libshared.so)

target_link_libraries(kuikly_entry
    PUBLIC
    libace_napi.z.so
    kuikly_render
    kuikly_shared
)
