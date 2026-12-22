package app.filex

import android.graphics.RuntimeShader
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb

fun glowPaint(source: String): GlowPaint = object : GlowPaint {
    private val shader = RuntimeShader(source)
    override fun set(name: String, vararg values: Float) = shader.setFloatUniform(name, values)
    override fun colour(name: String, value: Color) = shader.setColorUniform(name, value.toArgb())
    override fun brush() = ShaderBrush(shader)
}

fun DrawScope.canGlow() = drawContext.canvas.nativeCanvas.isHardwareAccelerated
