package app.filex

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import org.jetbrains.skia.SamplingMode

private class Paint(source: String) : GlowPaint {
    val shader = RuntimeShaderBuilder(RuntimeEffect.makeForShader(source))
    override fun set(name: String, vararg values: Float) = when (values.size) {
        1 -> shader.uniform(name, values[0])
        3 -> shader.uniform(name, values[0], values[1], values[2])
        else -> shader.uniform(name, values[0], values[1])
    }
    override fun colour(name: String, value: Color) = shader.uniform(name, value.red, value.green, value.blue, value.alpha)
    override fun picture(name: String, value: ImageBitmap) = shader.child(name, value.asSkiaBitmap().makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.DEFAULT))
    override fun brush() = shader.makeShader().let { made ->
        object : ShaderBrush() {
            override fun createShader(size: Size) = made
        }
    }
}

fun glowPaint(source: String): GlowPaint = Paint(source)

@Suppress("UnusedReceiverParameter")
fun DrawScope.canGlow() = true

/** Blurs what's behind it, unless that's 0, and then bends it. */
class Lens(source: String) {
    private val paint = Paint(source)
    fun effect(blur: Float, set: GlowPaint.() -> Unit): RenderEffect {
        paint.set()
        return ImageFilter.makeRuntimeShader(paint.shader, "content", if (blur == 0f) null else ImageFilter.makeBlur(blur, blur, FilterTileMode.CLAMP)).asComposeRenderEffect()
    }
}
