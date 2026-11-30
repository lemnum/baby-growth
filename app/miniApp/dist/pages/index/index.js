// Kuikly 页面容器。pageName 必须与 common:shared 中 @Page("...") 一致。
Page({
    onLoad(query) {
        const pageName = (query && query.page_name) || 'home';
        try {
            const render = require('../../lib/miniApp.js');
            if (render && typeof render.renderView === 'function') {
                render.renderView({
                    pageName,
                    statusBarHeight: 0,
                });
            }
        } catch (e) {
            console.warn('[Kuikly] 渲染器未就绪：', e);
            wx.showToast({ title: '请先构建 Kuikly bundle', icon: 'none' });
        }
    },
});
