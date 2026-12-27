package app.filex

import android.graphics.RuntimeShader
import android.graphics.Shader
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb

private class Paint(source: String) : GlowPaint {
    val shader = RuntimeShader(source)
    override fun set(name: String, vararg values: Float) = shader.setFloatUniform(name, values)
    override fun colour(name: String, value: Color) = shader.setColorUniform(name, value.toArgb())
    override fun brush() = ShaderBrush(shader)
}

fun glowPaint(source: String): GlowPaint = Paint(source)

fun DrawScope.canGlow() = drawContext.canvas.nativeCanvas.isHardwareAccelerated

/** Blurs what's behind glass, and then bends it. */
class Lens(source: String) {
    private val paint = Paint(source)
    fun effect(blur: Float, set: GlowPaint.() -> Unit): RenderEffect {
        paint.set()
        return android.graphics.RenderEffect.createChainEffect(
            android.graphics.RenderEffect.createRuntimeShaderEffect(paint.shader, "content"),
            android.graphics.RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP),
        ).asComposeRenderEffect()
    }
}
