package moe.chenxy.oppopods

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import moe.chenxy.oppopods.config.ConfigManager
import moe.chenxy.oppopods.ui.AppLocale
import moe.chenxy.oppopods.ui.AppTheme
import moe.chenxy.oppopods.ui.components.PodStatus
import moe.chenxy.oppopods.utils.PodImageLoader
import moe.chenxy.oppopods.utils.miuiStrongToast.data.BatteryParams
import moe.chenxy.oppopods.utils.miuiStrongToast.data.OppoPodsAction
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.ColorSchemeMode

/**
 * Bottom "case opened / just reconnected" card, ported from HuaweiPods' BottomPopupActivity.
 *
 * It is launched from com.android.bluetooth (see RfcommController.maybeShowBottomPopup), i.e.
 * the caller is the system Bluetooth process, so the background-activity-start restriction does
 * not apply and no overlay permission is needed.
 */
class BottomPopupActivity : ComponentActivity() {

    private var popupTarget by mutableStateOf<PopupTarget?>(null)
    private var popupDevice: BluetoothDevice? = null

    override fun attachBaseContext(newBase: Context) {
        AppLocale.rememberDeviceLocale(newBase)
        AppLocale.apply(
            newBase,
            newBase.getSharedPreferences(ConfigManager.PREFS_NAME, Context.MODE_PRIVATE)
                .getInt("app_language", AppLocale.DEFAULT)
        )
        super.attachBaseContext(newBase)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val target = resolveTarget(intent)
        if (target == null) {
            finish()
            return
        }
        popupTarget = target.target
        popupDevice = target.device

        val prefs = getSharedPreferences(ConfigManager.PREFS_NAME, Context.MODE_PRIVATE)
        setContent {
            val colorSchemeMode = when (prefs.getInt("theme_mode", 0)) {
                1 -> ColorSchemeMode.Light
                2 -> ColorSchemeMode.Dark
                else -> ColorSchemeMode.System
            }
            AppTheme(colorSchemeMode = colorSchemeMode, accentMode = prefs.getInt("accent_mode", 0)) {
                val current = popupTarget
                if (current != null) {
                    // Re-build card state when another device takes over the popup.
                    key(current.address) {
                        BottomPopupContent(
                            target = current,
                            onOpen = { openDetails(current) },
                            onFinish = { finish() },
                        )
                    }
                }
            }
        }
    }

    // singleTop: reuse this Activity when another device connects while the card is visible.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val target = resolveTarget(intent) ?: return
        popupTarget = target.target
        popupDevice = target.device
        setIntent(intent)
    }

    private fun openDetails(target: PopupTarget) {
        runCatching {
            startActivity(Intent(this, PuddingDetailActivity::class.java).apply {
                popupDevice?.let { putExtra(BluetoothDevice.EXTRA_DEVICE, it) }
                if (target.address.isNotBlank()) putExtra("bluetoothaddress", target.address)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }
        finish()
    }

    private data class Resolved(val device: BluetoothDevice?, val target: PopupTarget)

    @SuppressLint("MissingPermission")
    private fun resolveTarget(source: Intent): Resolved? {
        // Address and name travel as extras because this module process may not hold
        // BLUETOOTH_CONNECT, while the Bluetooth process that launches us always does.
        val address = source.getStringExtra("bluetoothaddress")
        val device = source.parcelableDevice(BluetoothDevice.EXTRA_DEVICE)
            ?: address?.let { runCatching { BluetoothAdapter.getDefaultAdapter()?.getRemoteDevice(it) }.getOrNull() }
        val resolvedAddress = address
            ?: runCatching { device?.address }.getOrNull()
            ?: return null
        if (resolvedAddress.isBlank()) return null
        val name = source.getStringExtra("device_name")
            ?: runCatching { device?.name ?: device?.alias }.getOrNull()
            ?: ""
        return Resolved(device, PopupTarget(address = resolvedAddress, deviceName = name))
    }

    @Suppress("DEPRECATION")
    private fun Intent.parcelableDevice(key: String): BluetoothDevice? =
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            getParcelableExtra(key, BluetoothDevice::class.java)
        } else {
            getParcelableExtra(key)
        }
}

private data class PopupTarget(val address: String, val deviceName: String)

private const val AUTO_DISMISS_MS = 6000L
private const val ANIM_MS = 280

@SuppressLint("UnspecifiedRegisterReceiverFlag")
@Composable
private fun BottomPopupContent(
    target: PopupTarget,
    onOpen: () -> Unit,
    onFinish: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember {
        context.getSharedPreferences(ConfigManager.PREFS_NAME, Context.MODE_PRIVATE)
    }
    val themeMode = remember { prefs.getInt("theme_mode", 0) }
    val isDark = when (themeMode) {
        1 -> false
        2 -> true
        else -> isSystemInDarkTheme()
    }
    val cardColor = if (isDark) Color(0xFF1C1C1E) else Color(0xFFFFFFFF)

    var visible by remember { mutableStateOf(false) }
    var finished by remember { mutableStateOf(false) }
    var battery by remember { mutableStateOf(BatteryParams()) }

    fun close() {
        if (finished) return
        finished = true
        visible = false
    }

    val receiver = remember(target) {
        object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                intent ?: return
                // Ignore state belonging to another earbud.
                val address = intent.getStringExtra("address")
                if (!address.isNullOrBlank() && !address.equals(target.address, ignoreCase = true)) return
                when (intent.action) {
                    OppoPodsAction.ACTION_PODS_BATTERY_CHANGED -> {
                        intent.getParcelableExtra("status", BatteryParams::class.java)?.let { battery = it }
                    }
                    OppoPodsAction.ACTION_PODS_DISCONNECTED -> close()
                }
            }
        }
    }

    DisposableEffect(target) {
        context.registerReceiver(receiver, IntentFilter().apply {
            addAction(OppoPodsAction.ACTION_PODS_BATTERY_CHANGED)
            addAction(OppoPodsAction.ACTION_PODS_CONNECTED)
            addAction(OppoPodsAction.ACTION_PODS_DISCONNECTED)
        }, Context.RECEIVER_EXPORTED)
        // UI_INIT marks this module UI as active (the Bluetooth process only pushes per-app
        // status while it is) and replays the cached battery; REFRESH_STATUS asks the earbuds
        // for one fresh snapshot so the card is never empty on entry.
        context.sendBroadcast(Intent(OppoPodsAction.ACTION_PODS_UI_INIT).apply {
            setPackage("com.android.bluetooth")
            addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        })
        context.sendBroadcast(Intent(OppoPodsAction.ACTION_REFRESH_STATUS).apply {
            setPackage("com.android.bluetooth")
            addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        })
        onDispose {
            runCatching { context.unregisterReceiver(receiver) }
            runCatching {
                context.sendBroadcast(Intent(OppoPodsAction.ACTION_PODS_UI_CLOSED).apply {
                    setPackage("com.android.bluetooth")
                    addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                })
            }
        }
    }

    LaunchedEffect(Unit) { visible = true }

    LaunchedEffect(target.address) {
        battery = BatteryParams()
        delay(AUTO_DISMISS_MS)
        close()
    }

    LaunchedEffect(finished) {
        if (finished) {
            delay(ANIM_MS.toLong() + 30L)
            onFinish()
        }
    }

    val boxBitmap = remember(target.address) {
        runCatching { PodImageLoader.loadBoxBitmap(context, prefs, target.address) }.getOrNull()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() },
            ) { close() },
        contentAlignment = Alignment.BottomCenter,
    ) {
        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(
                animationSpec = tween(ANIM_MS),
                initialOffsetY = { it },
            ) + fadeIn(tween(ANIM_MS)),
            exit = slideOutVertically(
                animationSpec = tween(ANIM_MS),
                targetOffsetY = { it },
            ) + fadeOut(tween(ANIM_MS)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 24.dp)
                    .background(cardColor, RoundedCornerShape(28.dp))
                    .clickable(
                        // Swallow taps inside the card so only the outside area dismisses it.
                        indication = null,
                        interactionSource = remember { MutableInteractionSource() },
                    ) { onOpen() }
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = target.deviceName.ifEmpty { stringResource(R.string.app_name) },
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = stringResource(R.string.bottom_popup_connected),
                    fontSize = 13.sp,
                    color = Color.Gray,
                )
                Spacer(Modifier.height(8.dp))
                if (boxBitmap != null) {
                    Image(
                        bitmap = boxBitmap.asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier.size(150.dp),
                    )
                }
                Spacer(Modifier.height(8.dp))
                PodStatus(batteryParams = battery)
                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    TextButton(
                        text = stringResource(R.string.done),
                        onClick = { close() },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}
