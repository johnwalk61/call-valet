package spam.blocker.service

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Context.TELECOM_SERVICE
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import spam.blocker.ui.widgets.FloatingWindow
import spam.blocker.util.Util
import spam.blocker.util.logi
import spam.blocker.util.spf

class CallStateReceiver : BroadcastReceiver() {
    private var handler: Handler = Handler(Looper.getMainLooper())

    companion object {
        // Overflow answering: calls no Assistant rule took get handed to
        // Walker Call Answer if still ringing after the configured delay.
        // Static so the pending task survives per-broadcast receiver instances.
        private val overflowHandler = Handler(Looper.getMainLooper())
        private var overflowTask: Runnable? = null

        private fun cancelOverflow() {
            overflowTask?.let { overflowHandler.removeCallbacks(it) }
            overflowTask = null
        }

        private fun scheduleOverflow(ctx: Context) {
            val delaySec = spf.BlockType(ctx).overflowAnswerDelaySec
            if (delaySec <= 0) return
            cancelOverflow()
            val task = Runnable {
                overflowTask = null
                fireOverflowAnswer(ctx.applicationContext)
            }
            overflowTask = task
            overflowHandler.postDelayed(task, delaySec * 1000L)
            logi("overflow answer scheduled in ${delaySec}s")
        }

        private fun fireOverflowAnswer(ctx: Context) {
            if (!AmcaBridge.isInstalled(ctx)) {
                logi("overflow answer: Walker Call Answer not installed")
                return
            }
            val bt = spf.BlockType(ctx)
            var greetingKind = "file"
            var greetingText = ""
            var audioPath = ""
            var grantUri: android.net.Uri? = null
            when (bt.assistantGreetingMode) {
                1 -> {
                    val text = bt.assistantGreetingText.trim()
                    if (text.isNotEmpty()) {
                        greetingText = text
                        val pre = AmcaBridge.prerecordedUriFor(ctx, text)
                        if (pre != null) {
                            audioPath = pre.toString()
                            grantUri = pre
                        } else {
                            greetingKind = "text"
                            greetingText = text
                        }
                    }
                }
                2 -> {
                    val uri = runCatching { android.net.Uri.parse(bt.assistantGreetingUri) }.getOrNull()
                    if (uri != null && bt.assistantGreetingUri.isNotBlank()) {
                        audioPath = uri.toString()
                        grantUri = uri
                    }
                }
            }
            if (greetingKind == "file" && audioPath.isEmpty()) {
                val silentUri = AmcaBridge.ensureSilentGreeting(ctx)
                if (silentUri == null) {
                    logi("overflow answer: silent greeting unavailable")
                    return
                }
                audioPath = silentUri.toString()
                grantUri = silentUri
            }
            logi("overflow answer: firing Walker Call Answer for still-ringing call")
            AmcaBridge.fireAssistantAnswer(ctx, 120, greetingKind, greetingText, audioPath, grantUri, reason = "Overflow")
        }
    }

    // Don't block calls that are not marked to block in CallScreenService.
    private fun shouldBlock(ctx: Context, currNumber: String): Boolean {
        // `numToBlock` and `lastCalledTime` are set in CallScreeningService,
        //   they are only set when the call is blocked by "answer + hang up"
        val spf = spf.Temporary(ctx)

        // 1. Check if the number matches
        val numToBlock = spf.lastCallToBlock
        if (numToBlock != Util.clearNumber(currNumber)) {
            return false
        }

        // 2. Check if the time since the `lastCalledTime` is less than 5 seconds,
        //   answer the call and hang up
        val lastCalledTime = spf.lastCallTime
        val now = System.currentTimeMillis()
        val tolerance = 5000 // 5 seconds
        return (now - lastCalledTime) < tolerance
    }

    private fun extractNumber(intent: Intent) : String {
        return intent.extras?.getString("incoming_number") ?: ""
    }

    override fun onReceive(ctx: Context, intent: Intent) {

        if (intent.action == "android.intent.action.PHONE_STATE") {

            val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE)

            when (state) {
                // This is triggered when it starts ringing
                TelephonyManager.EXTRA_STATE_RINGING -> {
                    logi("RINGING")

                    // 1. Blocked by "Answer+HangUp"?
                    val currNumber = extractNumber(intent)

                    val block = shouldBlock(ctx, currNumber)
                    if (block)
                        answerCall(ctx)

                    // Overflow: if this call is still ringing after the
                    // configured delay (user didn't answer, and no Assistant
                    // rule took it instantly), hand it to Walker Call Answer.
                    scheduleOverflow(ctx)
                }

                // This is triggered when a call is answered(in call)
                TelephonyManager.EXTRA_STATE_OFFHOOK -> {
                    logi("IN CALL")
                    cancelOverflow()

                    // 1. Dismiss the Caller ID window
                    if (spf.CallerID(ctx).isEnabled) {
                        FloatingWindow.hide(ctx)
                    }

                    // 2. Hang-up the call after "hang-up-delay" seconds
                    val currNumber = extractNumber(intent)
                    val block = shouldBlock(ctx, currNumber)
                    if (block) {
                        // Schedule a delayed hang-up task.
                        val delay = spf.Temporary(ctx).hangUpDelay.toLong() * 1000

                        handler.postDelayed({
                            endCall(ctx)
                        }, delay)
                    }
                }

                // This is triggered when any call ends
                TelephonyManager.EXTRA_STATE_IDLE -> {
//                    val currNumber = extractNumber(intent)
                    logi("IDLE")

                    // 1. Dismiss the Caller ID window
                    if (spf.CallerID(ctx).isEnabled) {
                        FloatingWindow.hide(ctx)
                    }

                    // 2. When the call ends before the hang-up delay, kill the hang-up task,
                    //  to prevent killing any following calls by mistake.
                    handler.removeCallbacksAndMessages(null)
                    cancelOverflow()
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun answerCall(ctx: Context) {
        val telMgr = ctx.getSystemService(TELECOM_SERVICE) as TelecomManager
        telMgr.acceptRingingCall()
        logi("answer call")
    }
    @SuppressLint("MissingPermission")
    private fun endCall(ctx: Context) {
        val telMgr = ctx.getSystemService(TELECOM_SERVICE) as TelecomManager
        telMgr.endCall()
        logi("end call")
    }
}