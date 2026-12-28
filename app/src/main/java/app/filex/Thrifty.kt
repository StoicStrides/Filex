package app.filex

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/** Whether the phone is saving its battery or getting warm. Then the glass is drawn in a way that takes less work. */
@Composable
fun rememberThrifty(): Boolean {
    val context = LocalContext.current
    val power = remember { context.getSystemService(PowerManager::class.java) }
    // Not every phone can say how warm it is.
    fun now() = power.isPowerSaveMode || runCatching { power.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE }.getOrDefault(false)
    var thrifty by remember { mutableStateOf(now()) }
    DisposableEffect(power) {
        val saver = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { thrifty = now() } }
        val warm = PowerManager.OnThermalStatusChangedListener { thrifty = now() }
        context.registerReceiver(saver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), Context.RECEIVER_NOT_EXPORTED)
        runCatching { power.addThermalStatusListener(context.mainExecutor, warm) }
        onDispose {
            context.unregisterReceiver(saver)
            runCatching { power.removeThermalStatusListener(warm) }
        }
    }
    return thrifty
}
