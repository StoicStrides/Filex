package app.filex

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.DrawScope
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder

fun glowPaint(source: String): GlowPaint = object : GlowPaint {
    private val shader = RuntimeShaderBuilder(RuntimeEffect.makeForShader(source))
    override fun set(name: String, vararg values: Float) = when (values.size) {
        1 -> shader.uniform(name, values[0])
        else -> shader.uniform(name, values[0], values[1])
    }
    override fun colour(name: String, value: Color) = shader.uniform(name, value.red, value.green, value.blue, value.alpha)
    override fun brush() = shader.makeShader().let { made ->
        object : ShaderBrush() {
            override fun createShader(size: Size) = made
        }
    }
}

@Suppress("UnusedReceiverParameter")
fun DrawScope.canGlow() = true
