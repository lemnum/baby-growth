package io.github.lemnum.growth.android

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import io.github.lemnum.growth.android.adapter.BabyExceptionAdapter
import io.github.lemnum.growth.android.adapter.BabyImageAdapter
import io.github.lemnum.growth.android.adapter.BabyLogAdapter
import io.github.lemnum.growth.android.adapter.BabyRouterAdapter
import io.github.lemnum.growth.android.adapter.BabyThreadAdapter
import com.tencent.kuikly.core.render.android.adapter.KuiklyRenderAdapterManager
import com.tencent.kuikly.core.render.android.expand.KuiklyRenderViewBaseDelegator
import com.tencent.kuikly.core.render.android.expand.KuiklyRenderViewBaseDelegatorDelegate
import org.json.JSONObject

/**
 * Kuikly 页面容器。
 *
 * 页面名由 [KEY_PAGE_NAME] 传入，对应 shared 模块中 @Page("...") 的声明。
 */
class KuiklyRenderActivity : AppCompatActivity() {

    private lateinit var container: ViewGroup
    private lateinit var loading: View
    private lateinit var delegator: KuiklyRenderViewBaseDelegator

    private val pageName: String
        get() = intent.getStringExtra(KEY_PAGE_NAME)?.takeIf { it.isNotEmpty() } ?: "home"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_kuikly)

        container = findViewById(R.id.kuikly_container)
        loading = findViewById(R.id.kuikly_loading)

        setupAdapters()
        setupImmersiveMode()

        delegator = KuiklyRenderViewBaseDelegator(object : KuiklyRenderViewBaseDelegatorDelegate {})
        delegator.onAttach(container, "", pageName, createPageData())
    }

    override fun onResume() {
        super.onResume()
        delegator.onResume()
    }

    override fun onPause() {
        super.onPause()
        delegator.onPause()
    }

    override fun onDestroy() {
        super.onDestroy()
        delegator.onDetach()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        @Suppress("DEPRECATION")
        if (!delegator.onBackPressed()) {
            super.onBackPressed()
        }
    }

    private fun setupAdapters() {
        with(KuiklyRenderAdapterManager) {
            if (krImageAdapter == null) krImageAdapter = BabyImageAdapter(applicationContext)
            if (krLogAdapter == null) krLogAdapter = BabyLogAdapter
            if (krUncaughtExceptionHandlerAdapter == null) {
                krUncaughtExceptionHandlerAdapter = BabyExceptionAdapter
            }
            if (krRouterAdapter == null) krRouterAdapter = BabyRouterAdapter()
            if (krThreadAdapter == null) krThreadAdapter = BabyThreadAdapter()
        }
    }

    private fun setupImmersiveMode() {
        window.statusBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        }
    }

    private fun createPageData(): Map<String, Any> {
        val raw = intent.getStringExtra(KEY_PAGE_DATA) ?: return emptyMap()
        val json = JSONObject(raw)
        return json.keys().asSequence().associateWith { json.get(it) }
    }

    companion object {
        private const val KEY_PAGE_NAME = "pageName"
        private const val KEY_PAGE_DATA = "pageData"

        fun start(context: Context, pageName: String, pageData: JSONObject) {
            val intent = Intent(context, KuiklyRenderActivity::class.java)
            intent.putExtra(KEY_PAGE_NAME, pageName)
            intent.putExtra(KEY_PAGE_DATA, pageData.toString())
            context.startActivity(intent)
        }
    }
}
