package io.github.lemnum.growth.android.adapter

import com.tencent.kuikly.core.render.android.adapter.IKRThreadAdapter
import java.util.concurrent.Executors

class BabyThreadAdapter : IKRThreadAdapter {

    override fun executeOnSubThread(task: () -> Unit) {
        executor.execute(task)
    }

    private companion object {
        val executor = Executors.newFixedThreadPool(2)
    }
}
