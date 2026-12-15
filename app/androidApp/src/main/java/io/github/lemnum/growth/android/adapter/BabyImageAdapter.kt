package io.github.lemnum.growth.android.adapter

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.Base64
import com.bumptech.glide.Glide
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import com.tencent.kuikly.core.render.android.adapter.HRImageLoadOption
import com.tencent.kuikly.core.render.android.adapter.IKRImageAdapter

/**
 * 图片适配器：支持 base64、assets、file、http(s)。
 * 后续可替换为带磁盘缓存的实现（宝宝照片量大时建议加）。
 */
class BabyImageAdapter(private val context: Context) : IKRImageAdapter {

    override fun fetchDrawable(
        imageLoadOption: HRImageLoadOption,
        callback: (drawable: Drawable?) -> Unit
    ) {
        val src = imageLoadOption.src
        when {
            src.startsWith("data:image") -> callback(decodeBase64(src))
            src.startsWith("assets://") -> load("file:///android_asset/" + src.removePrefix("assets://"), callback)
            else -> load(src, callback)
        }
    }

    private fun load(url: String, callback: (Drawable?) -> Unit) {
        Glide.with(context)
            .asDrawable()
            .load(url)
            .into(object : CustomTarget<Drawable>() {
                override fun onResourceReady(resource: Drawable, transition: Transition<in Drawable>?) {
                    callback(resource)
                }

                override fun onLoadCleared(placeholder: Drawable?) = callback(null)

                override fun onLoadFailed(errorDrawable: Drawable?) = callback(null)
            })
    }

    private fun decodeBase64(src: String): Drawable? {
        return runCatching {
            val bytes = Base64.decode(src.substringAfter(","), Base64.DEFAULT)
            BitmapDrawable(context.resources, BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        }.getOrNull()
    }
}
