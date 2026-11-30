/**
 * 把 ArkTS 侧的初始化入口接到 Kuikly 框架的 KuiklyNativeManager 上。
 *
 * loadNative() 的返回值会作为 handler 交给渲染器；具体调用链是：
 *   ArkTS → libkuikly_entry.so(NAPI) → libshared.so(Kotlin initKuikly)
 */
import { KuiklyNativeManager } from '@kuikly-open/render';
import Napi from 'libkuikly_entry.so';

class MyNativeManager extends KuiklyNativeManager {
  protected loadNative(): number {
    return Napi.initKuikly();
  }
}

// 全进程共用一个实例，所有 Kuikly 页面共享同一次运行时初始化
const globalNativeManager = new MyNativeManager();

export default globalNativeManager;
