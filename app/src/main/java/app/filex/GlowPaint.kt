package app.filex

import android.graphics.BitmapShader
import android.graphics.RuntimeShader
import android.graphics.Shader
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb

private class Paint(source: String) : GlowPaint {
    val shader = RuntimeShader(source)
    override fun set(name: String, vararg values: Float) = shader.setFloatUniform(name, values)
    override fun colour(name: String, value: Color) = shader.setColorUniform(name, value.toArgb())
    override fun brush() = ShaderBrush(shader)
    override fun picture(name: String, value: ImageBitmap) = shader.setInputBuffer(name, BitmapShader(value.asAndroidBitmap(), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { filterMode = BitmapShader.FILTER_MODE_NEAREST })
}

fun glowPaint(source: String): GlowPaint = Paint(source)

fun DrawScope.canGlow() = drawContext.canvas.nativeCanvas.isHardwareAccelerated

/** Blurs what's behind it, unless that's 0, and then bends it. */
class Lens(source: String) {
    private val paint = Paint(source)
    fun effect(blur: Float, set: GlowPaint.() -> Unit): RenderEffect {
        paint.set()
        val bends = android.graphics.RenderEffect.createRuntimeShaderEffect(paint.shader, "content")
        if (blur == 0f) return bends.asComposeRenderEffect()
        return android.graphics.RenderEffect.createChainEffect(bends, android.graphics.RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP)).asComposeRenderEffect()
    }
}
