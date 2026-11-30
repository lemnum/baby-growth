// Kuikly 微信小程序壳工程入口。
// lib/miniApp.js 由 :app:miniApp 构建产出（jsBrowserDevelopmentWebpack）。
App({
    onLaunch() {
        try {
            const render = require('./lib/miniApp.js');
            if (render && typeof render.initApp === 'function') {
                render.initApp({});
            }
        } catch (e) {
            console.warn('[Kuikly] bundle 尚未构建，请先执行：./gradlew :app:miniApp:jsBrowserDevelopmentWebpack');
        }
    },
});
