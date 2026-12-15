package io.github.lemnum.growth.android.adapter

import android.util.Log
import com.tencent.kuikly.core.render.android.adapter.IKRUncaughtExceptionHandlerAdapter

object BabyExceptionAdapter : IKRUncaughtExceptionHandlerAdapter {

    private const val TAG = "KuiklyError"

    override fun uncaughtException(throwable: Throwable) {
        Log.e(TAG, throwable.stackTraceToString())
    }
}
