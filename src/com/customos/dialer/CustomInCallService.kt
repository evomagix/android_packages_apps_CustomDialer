/*
 * SPDX-FileCopyrightText: 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.customos.dialer

import android.app.ActivityOptions
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.PowerManager
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.CallEndpoint
import android.telecom.DisconnectCause
import android.telecom.InCallService
import android.telecom.VideoProfile
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList

data class CallSnapshot(
    val id: String,
    val number: String,
    val displayName: String,
    val photoUri: String?,
    val state: Int,
    val connectTimeMillis: Long,
    val canHold: Boolean,
    val canMerge: Boolean,
    val isConference: Boolean,
)

data class InCallUiState(
    val calls: List<CallSnapshot> = emptyList(),
    val muted: Boolean = false,
    val audioRoute: Int = CallAudioState.ROUTE_EARPIECE,
    val supportedRouteMask: Int = CallAudioState.ROUTE_EARPIECE or CallAudioState.ROUTE_SPEAKER,
    val currentEndpoint: CallEndpoint? = null,
    val availableEndpoints: List<CallEndpoint> = emptyList(),
) {
    val primaryCall: CallSnapshot?
        get() = calls.firstOrNull { it.state == Call.STATE_RINGING }
            ?: calls.firstOrNull { it.state == Call.STATE_ACTIVE }
            ?: calls.firstOrNull { it.state == Call.STATE_DIALING || it.state == Call.STATE_CONNECTING }
            ?: calls.firstOrNull { it.state == Call.STATE_HOLDING }
            ?: calls.firstOrNull()

    val secondaryCall: CallSnapshot?
        get() {
            val primary = primaryCall ?: return null
            return calls.firstOrNull { it.id != primary.id }
        }
}

object CallController {
    private val _uiState = MutableStateFlow(InCallUiState())
    val uiState: StateFlow<InCallUiState> = _uiState.asStateFlow()

    @Volatile
    private var serviceRef: CustomInCallService? = null

    private val activeCalls = CopyOnWriteArrayList<Call>()
    private val callerCache = HashMap<String, Pair<String?, String?>>()

    internal fun attachService(service: CustomInCallService) {
        serviceRef = service
        publishState()
    }

    internal fun detachService(service: CustomInCallService) {
        if (serviceRef === service) {
            serviceRef = null
            activeCalls.clear()
            publishState()
        }
    }

    internal fun addCall(call: Call) {
        if (!activeCalls.contains(call)) activeCalls.add(call)
        publishState()
    }

    internal fun removeCall(call: Call) {
        activeCalls.remove(call)
        publishState()
    }

    internal fun onCallStateChanged() {
        publishState()
    }

    internal fun onAudioChanged(
        muted: Boolean,
        route: Int,
        mask: Int,
        currentEp: CallEndpoint?,
        availableEps: List<CallEndpoint>,
    ) {
        _uiState.value = _uiState.value.copy(
            muted = muted,
            audioRoute = route,
            supportedRouteMask = mask,
            currentEndpoint = currentEp,
            availableEndpoints = availableEps,
        )
        serviceRef?.updateProximityLock()
    }

    private fun publishState() {
        val ctx = serviceRef
        val snaps = activeCalls.map { call ->
            val details = call.details
            val number = details?.handle?.schemeSpecificPart.orEmpty()
            val isConf = details?.hasProperty(Call.Details.PROPERTY_CONFERENCE) == true
            val cached = if (ctx != null && number.isNotBlank()) {
                callerCache.getOrPut(number) { DialerRepository.lookupCallerInfo(ctx, number) }
            } else {
                null to null
            }
            val display = when {
                isConf -> "Conference"
                !cached.first.isNullOrBlank() -> cached.first!!
                !details?.callerDisplayName.isNullOrBlank() -> details.callerDisplayName!!
                number.isNotBlank() -> number
                else -> ctx?.getString(R.string.unknown_caller) ?: "Unknown"
            }
            val caps = details?.callCapabilities ?: 0
            CallSnapshot(
                id = System.identityHashCode(call).toString(),
                number = number,
                displayName = display,
                photoUri = cached.second,
                state = call.details?.state ?: Call.STATE_DISCONNECTED,
                connectTimeMillis = details?.connectTimeMillis ?: 0L,
                canHold = (caps and Call.Details.CAPABILITY_HOLD) != 0,
                canMerge = (caps and Call.Details.CAPABILITY_MERGE_CONFERENCE) != 0,
                isConference = isConf,
            )
        }
        _uiState.value = _uiState.value.copy(calls = snaps)
        serviceRef?.refreshNotificationAndProximity()
    }

    private fun findCall(id: String?): Call? {
        if (id != null) {
            activeCalls.firstOrNull { System.identityHashCode(it).toString() == id }?.let { return it }
        }
        val primaryId = _uiState.value.primaryCall?.id
        return activeCalls.firstOrNull { System.identityHashCode(it).toString() == primaryId }
            ?: activeCalls.firstOrNull()
    }

    fun answer(callId: String? = null) {
        findCall(callId)?.answer(VideoProfile.STATE_AUDIO_ONLY)
    }

    internal fun openInCallUi(showDialpad: Boolean = false) {
        serviceRef?.launchInCallUi(showDialpad)
    }

    fun reject(callId: String? = null, smsMessage: String? = null) {
        val c = findCall(callId) ?: return
        serviceRef?.markCallRejected(c)
        if (c.details?.state == Call.STATE_RINGING) {
            c.reject(!smsMessage.isNullOrBlank(), smsMessage)
        } else {
            c.disconnect()
        }
    }

    fun disconnect(callId: String? = null) {
        findCall(callId)?.disconnect()
    }

    fun toggleHold(callId: String? = null) {
        val c = findCall(callId) ?: return
        if (c.details?.state == Call.STATE_HOLDING) c.unhold() else c.hold()
    }

    fun swapCalls() {
        val sec = _uiState.value.secondaryCall ?: return
        val secCall = findCall(sec.id) ?: return
        if (secCall.details?.state == Call.STATE_HOLDING) {
            secCall.unhold()
        } else {
            findCall(_uiState.value.primaryCall?.id)?.hold()
        }
    }

    fun mergeConference() {
        val p = findCall(_uiState.value.primaryCall?.id) ?: return
        val s = findCall(_uiState.value.secondaryCall?.id)
        if (s != null) {
            p.conference(s)
        } else {
            p.mergeConference()
        }
    }

    fun playDtmf(digit: Char) {
        val c = findCall(_uiState.value.primaryCall?.id) ?: return
        c.playDtmfTone(digit)
        c.stopDtmfTone()
    }

    fun toggleMute() {
        val svc = serviceRef ?: return
        val next = !_uiState.value.muted
        svc.setMuted(next)
        _uiState.value = _uiState.value.copy(muted = next)
    }

    fun toggleSpeaker() {
        val svc = serviceRef ?: return
        val eps = _uiState.value.availableEndpoints
        val cur = _uiState.value.currentEndpoint
        if (eps.isNotEmpty() && cur != null) {
            val targetType = if (cur.endpointType == CallEndpoint.TYPE_SPEAKER) {
                CallEndpoint.TYPE_EARPIECE
            } else {
                CallEndpoint.TYPE_SPEAKER
            }
            val target = eps.firstOrNull { it.endpointType == targetType }
            if (target != null) {
                svc.requestCallEndpointChange(target, svc.mainExecutor) {}
                return
            }
        }
        val nextRoute = if (_uiState.value.audioRoute == CallAudioState.ROUTE_SPEAKER) {
            CallAudioState.ROUTE_EARPIECE
        } else {
            CallAudioState.ROUTE_SPEAKER
        }
        @Suppress("DEPRECATION")
        svc.setAudioRoute(nextRoute)
    }

    fun selectEndpoint(endpoint: CallEndpoint) {
        val svc = serviceRef ?: return
        svc.requestCallEndpointChange(endpoint, svc.mainExecutor) {}
    }
}

class CustomInCallService : InCallService() {

    companion object {
        private const val TAG = "CustomInCallService"
        private const val CH_INCOMING = "custom_dialer_incoming"
        private const val CH_ONGOING = "custom_dialer_ongoing"
        private const val CH_MISSED = "custom_dialer_missed"
        private const val NOTIF_ID = 5201
        private const val NOTIF_MISSED_BASE = 5300
    }

    private var proximityLock: PowerManager.WakeLock? = null
    private var currentEp: CallEndpoint? = null
    private var availableEps: List<CallEndpoint> = emptyList()
    private var isMutedState: Boolean = false
    private var legacyRoute: Int = CallAudioState.ROUTE_EARPIECE
    private var legacyMask: Int = CallAudioState.ROUTE_EARPIECE or CallAudioState.ROUTE_SPEAKER

    private val ringingCalls = Collections.synchronizedSet(HashSet<Int>())
    private val answeredCalls = Collections.synchronizedSet(HashSet<Int>())
    private val rejectedCalls = Collections.synchronizedSet(HashSet<Int>())
    private val missedNotifiedCalls = Collections.synchronizedSet(HashSet<Int>())

    private val callCallback = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) {
            val key = System.identityHashCode(call)
            var launchOnAnswer = false
            when (state) {
                Call.STATE_RINGING -> ringingCalls.add(key)
                Call.STATE_ACTIVE -> {
                    val firstActive = answeredCalls.add(key)
                    if (firstActive && ringingCalls.contains(key)) {
                        launchOnAnswer = true
                    }
                }
                Call.STATE_DISCONNECTED -> maybePostMissedCallNotification(call)
            }
            CallController.onCallStateChanged()
            if (launchOnAnswer) {
                launchInCallUi()
            }
        }

        override fun onDetailsChanged(call: Call, details: Call.Details) {
            CallController.onCallStateChanged()
        }
    }

    internal fun markCallRejected(call: Call) {
        rejectedCalls.add(System.identityHashCode(call))
    }

    override fun onCreate() {
        super.onCreate()
        ensureChannels()
        CallController.attachService(this)
    }

    override fun onDestroy() {
        releaseProximityLock()
        CallController.detachService(this)
        super.onDestroy()
    }

    private fun isScreenUnlockedAndInteractive(): Boolean {
        val pm = getSystemService(PowerManager::class.java)
        val km = getSystemService(KeyguardManager::class.java)
        return pm?.isInteractive == true && km?.isKeyguardLocked == false
    }

    internal fun launchInCallUi(showDialpad: Boolean = false) {
        val intent = Intent(this, InCallActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(InCallActivity.EXTRA_SHOW_DIALPAD, showDialpad)
        }
        try {
            val opts = ActivityOptions.makeBasic()
                .setPendingIntentBackgroundActivityStartMode(
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED,
                )
            startActivity(intent, opts.toBundle())
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to launch InCallActivity with ActivityOptions, retrying fallback", t)
            try {
                startActivity(intent)
            } catch (fallbackErr: Throwable) {
                Log.e(TAG, "Failed to launch InCallActivity", fallbackErr)
            }
        }
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        val key = System.identityHashCode(call)
        val state = call.details?.state
        when (state) {
            Call.STATE_RINGING -> ringingCalls.add(key)
            Call.STATE_ACTIVE -> answeredCalls.add(key)
        }
        call.registerCallback(callCallback)
        CallController.addCall(call)
        val showHeadsUpOnly = state == Call.STATE_RINGING && isScreenUnlockedAndInteractive()
        if (!showHeadsUpOnly) {
            launchInCallUi()
        }
    }

    override fun onBringToForeground(showDialpad: Boolean) {
        super.onBringToForeground(showDialpad)
        launchInCallUi(showDialpad)
    }

    override fun onCallRemoved(call: Call) {
        super.onCallRemoved(call)
        maybePostMissedCallNotification(call)
        val key = System.identityHashCode(call)
        ringingCalls.remove(key)
        answeredCalls.remove(key)
        rejectedCalls.remove(key)
        missedNotifiedCalls.remove(key)
        call.unregisterCallback(callCallback)
        CallController.removeCall(call)
    }

    override fun onMuteStateChanged(isMuted: Boolean) {
        super.onMuteStateChanged(isMuted)
        isMutedState = isMuted
        CallController.onAudioChanged(isMutedState, legacyRoute, legacyMask, currentEp, availableEps)
    }

    override fun onCallEndpointChanged(callEndpoint: CallEndpoint) {
        super.onCallEndpointChanged(callEndpoint)
        currentEp = callEndpoint
        legacyRoute = when (callEndpoint.endpointType) {
            CallEndpoint.TYPE_SPEAKER -> CallAudioState.ROUTE_SPEAKER
            CallEndpoint.TYPE_BLUETOOTH -> CallAudioState.ROUTE_BLUETOOTH
            CallEndpoint.TYPE_WIRED_HEADSET -> CallAudioState.ROUTE_WIRED_HEADSET
            else -> CallAudioState.ROUTE_EARPIECE
        }
        CallController.onAudioChanged(isMutedState, legacyRoute, legacyMask, currentEp, availableEps)
    }

    override fun onAvailableCallEndpointsChanged(availableEndpoints: List<CallEndpoint>) {
        super.onAvailableCallEndpointsChanged(availableEndpoints)
        availableEps = availableEndpoints
        CallController.onAudioChanged(isMutedState, legacyRoute, legacyMask, currentEp, availableEps)
    }

    @Suppress("DEPRECATION")
    override fun onCallAudioStateChanged(audioState: CallAudioState?) {
        super.onCallAudioStateChanged(audioState)
        if (audioState != null) {
            isMutedState = audioState.isMuted
            legacyRoute = audioState.route
            legacyMask = audioState.supportedRouteMask
            CallController.onAudioChanged(isMutedState, legacyRoute, legacyMask, currentEp, availableEps)
        }
    }

    internal fun refreshNotificationAndProximity() {
        val primary = CallController.uiState.value.primaryCall
        if (primary == null) {
            releaseProximityLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            return
        }

        val fullScreenPi = PendingIntent.getActivity(
            this,
            10,
            Intent(this, InCallActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val person = Person.Builder()
            .setName(primary.displayName)
            .setImportant(true)
            .build()

        val notif = if (primary.state == Call.STATE_RINGING) {
            val answerPi = PendingIntent.getBroadcast(
                this,
                11,
                Intent(this, CallActionReceiver::class.java).apply {
                    action = CallActionReceiver.ACTION_ANSWER
                    putExtra(CallActionReceiver.EXTRA_CALL_ID, primary.id)
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val declinePi = PendingIntent.getBroadcast(
                this,
                12,
                Intent(this, CallActionReceiver::class.java).apply {
                    action = CallActionReceiver.ACTION_DECLINE
                    putExtra(CallActionReceiver.EXTRA_CALL_ID, primary.id)
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            Notification.Builder(this, CH_INCOMING)
                .setSmallIcon(android.R.drawable.sym_action_call)
                .setCategory(Notification.CATEGORY_CALL)
                .setOngoing(true)
                .setFullScreenIntent(fullScreenPi, true)
                .setContentIntent(fullScreenPi)
                .setStyle(Notification.CallStyle.forIncomingCall(person, declinePi, answerPi))
                .build()
        } else {
            val hangupPi = PendingIntent.getBroadcast(
                this,
                13,
                Intent(this, CallActionReceiver::class.java).apply {
                    action = CallActionReceiver.ACTION_HANGUP
                    putExtra(CallActionReceiver.EXTRA_CALL_ID, primary.id)
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val builder = Notification.Builder(this, CH_ONGOING)
                .setSmallIcon(android.R.drawable.stat_sys_phone_call)
                .setCategory(Notification.CATEGORY_CALL)
                .setOngoing(true)
                .setContentIntent(fullScreenPi)
                .setUsesChronometer(primary.state == Call.STATE_ACTIVE && primary.connectTimeMillis > 0L)
                .setWhen(if (primary.connectTimeMillis > 0L) primary.connectTimeMillis else System.currentTimeMillis())
                .setStyle(Notification.CallStyle.forOngoingCall(person, hangupPi))
            if (primary.state == Call.STATE_DIALING || primary.state == Call.STATE_CONNECTING) {
                builder.setFullScreenIntent(fullScreenPi, true)
            }
            builder.build()
        }

        runCatching {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL)
        }
        updateProximityLock()
    }

    internal fun updateProximityLock() {
        val state = CallController.uiState.value
        val active = state.primaryCall?.state
        val usingEarpiece = state.audioRoute == CallAudioState.ROUTE_EARPIECE
        val shouldLock = usingEarpiece &&
            (active == Call.STATE_ACTIVE || active == Call.STATE_DIALING || active == Call.STATE_CONNECTING)

        if (shouldLock) {
            if (proximityLock == null) {
                val pm = getSystemService(PowerManager::class.java)
                if (pm != null && pm.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) {
                    proximityLock = pm.newWakeLock(
                        PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK,
                        "CustomDialer:Proximity",
                    )
                }
            }
            if (proximityLock?.isHeld == false) {
                runCatching { proximityLock?.acquire(4 * 60 * 60 * 1000L) }
            }
        } else {
            releaseProximityLock()
        }
    }

    private fun releaseProximityLock() {
        if (proximityLock?.isHeld == true) {
            runCatching { proximityLock?.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY) }
        }
    }

    private fun maybePostMissedCallNotification(call: Call) {
        val key = System.identityHashCode(call)
        if (!ringingCalls.contains(key)) return
        if (answeredCalls.contains(key)) return
        if (rejectedCalls.contains(key)) return
        val causeCode = call.details?.disconnectCause?.code
        if (causeCode == DisconnectCause.REJECTED ||
            causeCode == DisconnectCause.LOCAL ||
            causeCode == DisconnectCause.ANSWERED_ELSEWHERE
        ) {
            return
        }
        if (!missedNotifiedCalls.add(key)) return

        val details = call.details
        val number = details?.handle?.schemeSpecificPart.orEmpty()
        val cachedName = if (number.isNotBlank()) {
            DialerRepository.lookupCallerInfo(this, number).first
        } else {
            null
        }
        val displayName = when {
            !cachedName.isNullOrBlank() -> cachedName
            !details?.callerDisplayName.isNullOrBlank() -> details.callerDisplayName!!
            number.isNotBlank() -> number
            else -> getString(R.string.unknown_caller)
        }

        val notifId = NOTIF_MISSED_BASE + (key and 0x7FFF)
        val openRecentsPi = PendingIntent.getActivity(
            this,
            notifId,
            Intent(this, CustomDialerActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val builder = Notification.Builder(this, CH_MISSED)
            .setSmallIcon(android.R.drawable.stat_notify_missed_call)
            .setCategory(Notification.CATEGORY_MISSED_CALL)
            .setContentTitle(getString(R.string.missed_call_title))
            .setContentText(displayName)
            .setShowWhen(true)
            .setWhen(System.currentTimeMillis())
            .setAutoCancel(true)
            .setContentIntent(openRecentsPi)

        if (number.isNotBlank()) {
            val callbackPi = PendingIntent.getBroadcast(
                this,
                notifId * 2 + 1,
                Intent(this, CallActionReceiver::class.java).apply {
                    action = CallActionReceiver.ACTION_CALLBACK
                    putExtra(CallActionReceiver.EXTRA_NUMBER, number)
                    putExtra(CallActionReceiver.EXTRA_NOTIF_ID, notifId)
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            builder.addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.sym_action_call),
                    getString(R.string.action_call_back),
                    callbackPi,
                ).build(),
            )

            val smsPi = PendingIntent.getActivity(
                this,
                notifId * 2 + 2,
                Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$number")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            builder.addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.sym_action_chat),
                    getString(R.string.send_sms),
                    smsPi,
                ).build(),
            )
        }

        val nm = getSystemService(NotificationManager::class.java)
        runCatching { nm?.notify(notifId, builder.build()) }
    }

    private fun ensureChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        val inc = NotificationChannel(
            CH_INCOMING,
            getString(R.string.notif_channel_incoming),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            setSound(null, null)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        val ong = NotificationChannel(
            CH_ONGOING,
            getString(R.string.notif_channel_ongoing),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            setSound(null, null)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        val missed = NotificationChannel(
            CH_MISSED,
            getString(R.string.notif_channel_missed),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        nm.createNotificationChannel(inc)
        nm.createNotificationChannel(ong)
        nm.createNotificationChannel(missed)
    }
}

class CallActionReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_ANSWER = "com.customos.dialer.ACTION_ANSWER"
        const val ACTION_DECLINE = "com.customos.dialer.ACTION_DECLINE"
        const val ACTION_HANGUP = "com.customos.dialer.ACTION_HANGUP"
        const val ACTION_CALLBACK = "com.customos.dialer.ACTION_CALLBACK"
        const val EXTRA_CALL_ID = "call_id"
        const val EXTRA_NUMBER = "number"
        const val EXTRA_NOTIF_ID = "notif_id"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val callId = intent.getStringExtra(EXTRA_CALL_ID)
        when (intent.action) {
            ACTION_ANSWER -> {
                CallController.answer(callId)
                if (CallController.uiState.value.calls.isNotEmpty()) {
                    CallController.openInCallUi()
                }
            }
            ACTION_DECLINE -> CallController.reject(callId)
            ACTION_HANGUP -> CallController.disconnect(callId)
            ACTION_CALLBACK -> {
                val notifId = intent.getIntExtra(EXTRA_NOTIF_ID, -1)
                if (notifId >= 0) {
                    runCatching {
                        context.getSystemService(NotificationManager::class.java)?.cancel(notifId)
                    }
                }
                val number = intent.getStringExtra(EXTRA_NUMBER)
                if (!number.isNullOrBlank()) {
                    DialerRepository.placeCall(context, number)
                }
            }
        }
    }
}
