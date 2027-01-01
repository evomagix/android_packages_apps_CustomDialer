/*
 * SPDX-FileCopyrightText: 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.customos.dialer

import android.content.Intent
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.CallEndpoint
import android.telecom.TelecomManager
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddIcCall
import androidx.compose.material.icons.rounded.BluetoothAudio
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.CallMerge
import androidx.compose.material.icons.rounded.Dialpad
import androidx.compose.material.icons.rounded.Headset
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhoneInTalk
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SwapCalls
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.util.Locale

class InCallActivity : ComponentActivity() {
    companion object {
        const val EXTRA_SHOW_DIALPAD = "com.customos.dialer.EXTRA_SHOW_DIALPAD"
    }

    private val showDialpadState = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        if (intent?.getBooleanExtra(EXTRA_SHOW_DIALPAD, false) == true) {
            showDialpadState.value = true
        }

        setContent {
            DialerTheme {
                InCallScreen(
                    showDtmf = showDialpadState.value,
                    onShowDtmfChange = { showDialpadState.value = it },
                    onFinish = { finish() },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_SHOW_DIALPAD, false)) {
            showDialpadState.value = true
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            val primary = CallController.uiState.value.primaryCall
            if (primary?.state == Call.STATE_RINGING) {
                val tm = getSystemService(TelecomManager::class.java)
                runCatching { tm?.silenceRinger() }
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }
}

@Composable
internal fun DialerTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val darkTheme = isSystemInDarkTheme()
    val amoled = remember(context) {
        Settings.Secure.getInt(context.contentResolver, "custom_monet_amoled_black", 0) == 1
    }
    val baseScheme = if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    val scheme = if (darkTheme && amoled) {
        baseScheme.copy(
            background = Color.Black,
            surface = Color.Black,
            surfaceContainerLowest = Color.Black,
            surfaceContainerLow = Color(0xFF0A0A0A),
            surfaceContainer = Color(0xFF121212),
        )
    } else {
        baseScheme
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

@Composable
private fun InCallScreen(
    showDtmf: Boolean,
    onShowDtmfChange: (Boolean) -> Unit,
    onFinish: () -> Unit,
) {
    val context = LocalContext.current
    val state by CallController.uiState.collectAsState()
    val primary = state.primaryCall
    val secondary = state.secondaryCall

    var dtmfInput by remember { mutableStateOf("") }
    var showAudioPicker by remember { mutableStateOf(false) }
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }

    val toneGen = remember {
        runCatching { ToneGenerator(AudioManager.STREAM_VOICE_CALL, 70) }.getOrNull()
    }
    DisposableEffect(Unit) {
        onDispose { runCatching { toneGen?.release() } }
    }

    LaunchedEffect(state.calls.isEmpty()) {
        if (state.calls.isEmpty()) {
            delay(450)
            if (CallController.uiState.value.calls.isEmpty()) onFinish()
        }
    }

    LaunchedEffect(primary?.state) {
        while (primary?.state == Call.STATE_ACTIVE) {
            nowMillis = System.currentTimeMillis()
            delay(1000)
        }
    }

    val gradient = Brush.verticalGradient(
        colors = listOf(
            Color(0xFF071B3E),
            Color(0xFF0D2F6B),
            Color(0xFF040914),
        ),
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(gradient)
            .safeDrawingPadding()
            .padding(horizontal = 24.dp, vertical = 20.dp),
    ) {
        if (primary == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    stringResource(R.string.call_ended),
                    color = Color.White,
                    style = MaterialTheme.typography.headlineSmall,
                )
            }
            return@Box
        }

        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // Secondary call banner (Hold / Swap / Merge)
            if (secondary != null) {
                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.White.copy(alpha = 0.14f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(secondary.displayName, color = Color.White, fontWeight = FontWeight.SemiBold)
                            Text(
                                stringResource(R.string.call_holding),
                                color = Color.White.copy(alpha = 0.75f),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                        TextButton(onClick = { CallController.swapCalls() }) {
                            Icon(Icons.Rounded.SwapCalls, null, tint = Color(0xFF80D8FF))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.action_swap), color = Color(0xFF80D8FF))
                        }
                        if (primary.canMerge || secondary.canMerge) {
                            TextButton(onClick = { CallController.mergeConference() }) {
                                Icon(Icons.Rounded.CallMerge, null, tint = Color(0xFF80D8FF))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.action_merge), color = Color(0xFF80D8FF))
                            }
                        }
                    }
                }
            } else {
                Spacer(Modifier.height(8.dp))
            }

            // Caller hero block
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                val photoBmp = remember(primary.photoUri) {
                    primary.photoUri?.let { uriStr ->
                        runCatching {
                            context.contentResolver.openInputStream(Uri.parse(uriStr))?.use {
                                BitmapFactory.decodeStream(it)
                            }
                        }.getOrNull()
                    }
                }
                if (photoBmp != null) {
                    Image(
                        bitmap = photoBmp.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(112.dp)
                            .clip(CircleShape),
                    )
                } else {
                    Surface(
                        shape = CircleShape,
                        color = Color(0xFF40C4FF).copy(alpha = 0.22f),
                        modifier = Modifier.size(112.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = primary.displayName.firstOrNull()?.uppercaseChar()?.toString() ?: "?",
                                color = Color.White,
                                fontSize = 44.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(18.dp))
                Text(
                    text = primary.displayName,
                    color = Color.White,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                )
                if (primary.number.isNotBlank() && primary.number != primary.displayName) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = primary.number,
                        color = Color.White.copy(alpha = 0.78f),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                Spacer(Modifier.height(8.dp))
                val statusText = when (primary.state) {
                    Call.STATE_RINGING -> stringResource(R.string.call_incoming)
                    Call.STATE_DIALING -> stringResource(R.string.call_dialing)
                    Call.STATE_CONNECTING -> stringResource(R.string.call_connecting)
                    Call.STATE_HOLDING -> stringResource(R.string.call_holding)
                    Call.STATE_ACTIVE -> {
                        if (primary.connectTimeMillis > 0L) {
                            val secs = ((nowMillis - primary.connectTimeMillis).coerceAtLeast(0L)) / 1000L
                            String.format(Locale.US, "%02d:%02d", secs / 60, secs % 60)
                        } else {
                            "00:00"
                        }
                    }
                    else -> stringResource(R.string.call_ended)
                }
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color.White.copy(alpha = 0.14f),
                ) {
                    Text(
                        text = statusText,
                        color = Color(0xFF80D8FF),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                    )
                }
            }

            // Bottom controls: Incoming vs Active/Dialing
            if (primary.state == Call.STATE_RINGING) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    val reply1 = stringResource(R.string.quick_reply_1)
                    val reply2 = stringResource(R.string.quick_reply_2)
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        AssistChip(
                            onClick = { CallController.reject(primary.id, reply1) },
                            label = { Text(reply1, color = Color.White) },
                        )
                        AssistChip(
                            onClick = { CallController.reject(primary.id, reply2) },
                            label = { Text(reply2, color = Color.White) },
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 16.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            FilledIconButton(
                                onClick = { CallController.reject(primary.id) },
                                modifier = Modifier.size(76.dp),
                                shape = CircleShape,
                                colors = IconButtonDefaults.filledIconButtonColors(
                                    containerColor = Color(0xFFD32F2F),
                                    contentColor = Color.White,
                                ),
                            ) {
                                Icon(Icons.Rounded.CallEnd, null, modifier = Modifier.size(34.dp))
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(stringResource(R.string.action_decline), color = Color.White)
                        }

                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            FilledIconButton(
                                onClick = { CallController.answer(primary.id) },
                                modifier = Modifier.size(76.dp),
                                shape = CircleShape,
                                colors = IconButtonDefaults.filledIconButtonColors(
                                    containerColor = Color(0xFF2E7D32),
                                    contentColor = Color.White,
                                ),
                            ) {
                                Icon(Icons.Rounded.Call, null, modifier = Modifier.size(34.dp))
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(stringResource(R.string.action_answer), color = Color.White)
                        }
                    }
                }
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (showDtmf) {
                        Card(
                            shape = RoundedCornerShape(24.dp),
                            colors = CardDefaults.cardColors(containerColor = Color.White.copy(alpha = 0.12f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                if (dtmfInput.isNotEmpty()) {
                                    Text(
                                        dtmfInput,
                                        color = Color.White,
                                        style = MaterialTheme.typography.titleLarge,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(bottom = 8.dp),
                                    )
                                }
                                val rows = listOf(
                                    listOf('1', '2', '3'),
                                    listOf('4', '5', '6'),
                                    listOf('7', '8', '9'),
                                    listOf('*', '0', '#'),
                                )
                                rows.forEach { row ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceEvenly,
                                    ) {
                                        row.forEach { digit ->
                                            TextButton(
                                                onClick = {
                                                    dtmfInput += digit
                                                    CallController.playDtmf(digit)
                                                    playLocalDtmfTone(toneGen, digit)
                                                },
                                                modifier = Modifier.size(56.dp),
                                            ) {
                                                Text(
                                                    digit.toString(),
                                                    color = Color.White,
                                                    fontSize = 24.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        val speakerOn = state.audioRoute == CallAudioState.ROUTE_SPEAKER
                        val btOn = state.audioRoute == CallAudioState.ROUTE_BLUETOOTH
                        val onHold = primary.state == Call.STATE_HOLDING

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                        ) {
                            InCallActionButton(
                                icon = if (state.muted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                                label = stringResource(R.string.action_mute),
                                active = state.muted,
                                onClick = { CallController.toggleMute() },
                            )
                            InCallActionButton(
                                icon = Icons.Rounded.Dialpad,
                                label = stringResource(R.string.action_keypad),
                                active = showDtmf,
                                onClick = { onShowDtmfChange(true) },
                            )
                            InCallActionButton(
                                icon = Icons.Rounded.VolumeUp,
                                label = stringResource(R.string.action_speaker),
                                active = speakerOn,
                                onClick = { CallController.toggleSpeaker() },
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                        ) {
                            InCallActionButton(
                                icon = if (btOn) Icons.Rounded.BluetoothAudio else Icons.Rounded.Headset,
                                label = stringResource(R.string.action_bluetooth),
                                active = btOn,
                                onClick = {
                                    if (state.availableEndpoints.size > 1) {
                                        showAudioPicker = true
                                    } else {
                                        CallController.toggleSpeaker()
                                    }
                                },
                            )
                            InCallActionButton(
                                icon = if (onHold) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                label = stringResource(R.string.action_hold),
                                active = onHold,
                                enabled = primary.canHold || onHold,
                                onClick = { CallController.toggleHold(primary.id) },
                            )
                            InCallActionButton(
                                icon = Icons.Rounded.AddIcCall,
                                label = stringResource(R.string.action_add_call),
                                active = false,
                                onClick = {
                                    val i = Intent(context, CustomDialerActivity::class.java).apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                    context.startActivity(i)
                                },
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(24.dp),
                        modifier = Modifier.padding(top = 6.dp, bottom = 10.dp),
                    ) {
                        if (showDtmf) {
                            FilledTonalIconButton(
                                onClick = { onShowDtmfChange(false) },
                                modifier = Modifier.size(56.dp),
                            ) {
                                Icon(Icons.Rounded.Dialpad, null)
                            }
                        }
                        FilledIconButton(
                            onClick = { CallController.disconnect(primary.id) },
                            modifier = Modifier.size(76.dp),
                            shape = CircleShape,
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = Color(0xFFD32F2F),
                                contentColor = Color.White,
                            ),
                        ) {
                            Icon(Icons.Rounded.CallEnd, contentDescription = stringResource(R.string.action_hangup), modifier = Modifier.size(34.dp))
                        }
                    }
                }
            }
        }
    }

    if (showAudioPicker) {
        AlertDialog(
            onDismissRequest = { showAudioPicker = false },
            title = { Text(stringResource(R.string.audio_route_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.availableEndpoints.forEach { ep ->
                        val epName = ep.endpointName.toString().ifBlank {
                            when (ep.endpointType) {
                                CallEndpoint.TYPE_SPEAKER -> stringResource(R.string.audio_speaker)
                                CallEndpoint.TYPE_BLUETOOTH -> stringResource(R.string.audio_bluetooth)
                                CallEndpoint.TYPE_WIRED_HEADSET -> stringResource(R.string.audio_wired)
                                else -> stringResource(R.string.audio_earpiece)
                            }
                        }
                        val selected = ep.identifier == state.currentEndpoint?.identifier
                        Card(
                            onClick = {
                                CallController.selectEndpoint(ep)
                                showAudioPicker = false
                            },
                            colors = CardDefaults.cardColors(
                                containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceContainer,
                            ),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    when (ep.endpointType) {
                                        CallEndpoint.TYPE_SPEAKER -> Icons.Rounded.VolumeUp
                                        CallEndpoint.TYPE_BLUETOOTH -> Icons.Rounded.BluetoothAudio
                                        CallEndpoint.TYPE_WIRED_HEADSET -> Icons.Rounded.Headset
                                        else -> Icons.Rounded.PhoneInTalk
                                    },
                                    contentDescription = null,
                                )
                                Spacer(Modifier.width(12.dp))
                                Text(epName, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showAudioPicker = false }) { Text("OK") }
            },
        )
    }
}

@Composable
private fun InCallActionButton(
    icon: ImageVector,
    label: String,
    active: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        FilledIconButton(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier.size(62.dp),
            shape = CircleShape,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = if (active) Color(0xFF40C4FF) else Color.White.copy(alpha = 0.16f),
                contentColor = if (active) Color(0xFF04142E) else Color.White,
            ),
        ) {
            Icon(icon, contentDescription = label, modifier = Modifier.size(26.dp))
        }
        Spacer(Modifier.height(6.dp))
        Text(label, color = Color.White.copy(alpha = 0.9f), style = MaterialTheme.typography.labelMedium)
    }
}

private fun playLocalDtmfTone(gen: ToneGenerator?, digit: Char) {
    if (gen == null) return
    val tone = when (digit) {
        '0' -> ToneGenerator.TONE_DTMF_0
        '1' -> ToneGenerator.TONE_DTMF_1
        '2' -> ToneGenerator.TONE_DTMF_2
        '3' -> ToneGenerator.TONE_DTMF_3
        '4' -> ToneGenerator.TONE_DTMF_4
        '5' -> ToneGenerator.TONE_DTMF_5
        '6' -> ToneGenerator.TONE_DTMF_6
        '7' -> ToneGenerator.TONE_DTMF_7
        '8' -> ToneGenerator.TONE_DTMF_8
        '9' -> ToneGenerator.TONE_DTMF_9
        '*' -> ToneGenerator.TONE_DTMF_S
        '#' -> ToneGenerator.TONE_DTMF_P
        else -> return
    }
    runCatching { gen.startTone(tone, 110) }
}
