/**
 * 鸿蒙侧承载 Kuikly 的页面。
 *
 * pageName 必须与 @Page("home") 一致 —— 页面本身写在 Kotlin 的
 * common/shared 模块里，这里只是一层原生容器。
 */
import { KRRecord, KRRenderNativeMode, Kuikly } from '@kuikly-open/render';
import globalNativeManager from '../kuikly/MyNativeManager';
import { KuiklyViewDelegate } from '../kuikly/KuiklyViewDelegate';

@Entry
@Component
struct Index {
  private kuiklyViewDelegate: KuiklyViewDelegate = new KuiklyViewDelegate();

  build() {
    Stack() {
      Kuikly({
        pageName: 'home',
        pageData: {} as KRRecord,
        delegate: this.kuiklyViewDelegate,
        contextCode: '',
        executeMode: KRRenderNativeMode.Native,
        nativeManager: globalNativeManager
      })
    }
    .width('100%')
    .height('100%')
    .expandSafeArea([SafeAreaType.KEYBOARD])
  }
}
