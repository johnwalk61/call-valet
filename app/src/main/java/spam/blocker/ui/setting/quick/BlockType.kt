package spam.blocker.ui.setting.quick

import android.content.Intent
import android.provider.Settings
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.Composable
import kotlinx.coroutines.delay
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import spam.blocker.G
import com.walker.callvalet.R
import spam.blocker.def.Def
import spam.blocker.def.Def.DEFAULT_HANG_UP_DELAY
import spam.blocker.service.AmcaBridge
import spam.blocker.util.SuiteGrants
import spam.blocker.ui.setting.LabeledRow
import spam.blocker.ui.widgets.Button
import spam.blocker.ui.widgets.SwitchBox
import spam.blocker.ui.widgets.ComboBox
import spam.blocker.ui.widgets.GreyIcon18
import spam.blocker.ui.widgets.GreyIcon20
import spam.blocker.ui.widgets.GreyLabel
import spam.blocker.ui.widgets.LabelItem
import spam.blocker.ui.widgets.NumberInputBox
import spam.blocker.ui.widgets.FileChooser
import spam.blocker.ui.widgets.InitFile
import spam.blocker.ui.widgets.PopupDialog
import spam.blocker.ui.widgets.StrInputBox
import spam.blocker.ui.widgets.RowVCenterSpaced
import spam.blocker.ui.widgets.Str
import spam.blocker.ui.widgets.StrokeButton
import spam.blocker.util.Permission
import spam.blocker.util.PermissionWrapper
import spam.blocker.util.spf

@Composable
fun ConfigHangUp(
    trigger: MutableState<Boolean>,
    delay: MutableIntState,
) {
    PopupDialog(
        trigger = trigger,
        content = {
            NumberInputBox(
                intValue = delay.intValue,
                onValueChange = { newValue, hasError ->
                    if (!hasError && newValue != null) {
                        delay.intValue = newValue
                    }
                },
                labelId = R.string.delay,
                leadingIconId = R.drawable.ic_duration,
                helpTooltipId = R.string.help_hang_up_delay
            )
        })
}

@Composable
fun BlockType() {
    val ctx = LocalContext.current
    val spf = spf.BlockType(ctx)

    val selected = remember {
        mutableIntStateOf(spf.type)
    }

    val options = remember {
        val icons = listOf(
            R.drawable.ic_call_blocked,
            R.drawable.ic_call_miss,
            R.drawable.ic_hang,
            R.drawable.ic_assistant,
        )
        ctx.resources.getStringArray(R.array.block_type_list).mapIndexed { index, label ->
            LabelItem(
                label = label,
                leadingIcon = { GreyIcon20(icons[index]) },
                onClick = {
                    when (index) {
                        0, 1 -> { // Reject, Silence
                            spf.type = index
                            selected.intValue = index
                        }

                        2 -> { // Hang Up

                            G.permissionChain.ask(
                                ctx,
                                listOf(
                                    PermissionWrapper(Permission.phoneState),
                                    PermissionWrapper(Permission.callLog), // needed by `intent.extras?.getString("incoming_number")`
                                    PermissionWrapper(Permission.answerCalls)
                                )
                            ) { granted ->
                                if (granted) {
                                    spf.type = index
                                    selected.intValue = index
                                } else {
                                    selected.intValue = spf.type
                                }
                            }
                        }

                        3 -> { // Assistant (AM Call Assistant answers + records)
                            if (AmcaBridge.isInstalled(ctx)) {
                                if ((spf.delay.toIntOrNull() ?: 0) < 10) spf.delay = "120"
                                spf.type = index
                                selected.intValue = index
                            } else {
                                Toast.makeText(ctx, R.string.assistant_amca_missing, Toast.LENGTH_LONG).show()
                                selected.intValue = spf.type
                            }
                        }
                    }
                }
            )
        }
    }



    LabeledRow(
        R.string.block_type,
        helpTooltip = Str(R.string.help_block_type),
        content = {
            val C = G.palette
            RowVCenterSpaced(4) {

                if (selected.intValue == Def.BLOCK_TYPE_ANSWER_AND_HANGUP || selected.intValue == Def.BLOCK_TYPE_ASSISTANT) {
                    val delay = remember {
                        mutableIntStateOf(spf.delay.toIntOrNull() ?: DEFAULT_HANG_UP_DELAY)
                    }
                    LaunchedEffect(delay.intValue) {
                        spf.delay = delay.intValue.toString()
                    }

                    val popupTrigger = rememberSaveable { mutableStateOf(false) }
                    ConfigHangUp(popupTrigger, delay)

                    StrokeButton(
                        label = "${delay.intValue} ${Str(R.string.seconds_short)}",
                        color = C.textGrey,
                    ) {
                        popupTrigger.value = true
                    }
                }

                ComboBox(
                    options,
                    selected.intValue,
                )
            }
        }
    )

    if (selected.intValue == Def.BLOCK_TYPE_ASSISTANT) {
        val greetingMode = remember { mutableIntStateOf(spf.assistantGreetingMode) }
        val greetingText = remember { mutableStateOf(spf.assistantGreetingText) }
        // Prerecord the spoken greeting as soon as entry settles (debounced):
        // at call time it fires as an audio file with no synthesis latency.
        LaunchedEffect(greetingText.value, greetingMode.intValue) {
            if (greetingMode.intValue == 1) {
                delay(900)
                val entered = greetingText.value.trim()
                if (entered.isNotEmpty()) {
                    AmcaBridge.prerecordGreetingText(ctx, entered)
                }
            }
        }
        val greetingUri = remember { mutableStateOf(spf.assistantGreetingUri) }
        val greetingOptions = remember {
            ctx.resources.getStringArray(R.array.assistant_greeting_list).mapIndexed { index, label ->
                LabelItem(
                    label = label,
                    onClick = {
                        greetingMode.intValue = index
                        spf.assistantGreetingMode = index
                    }
                )
            }
        }

        val textPopup = rememberSaveable { mutableStateOf(false) }
        if (textPopup.value) {
            PopupDialog(
                trigger = textPopup,
                content = {
                    StrInputBox(
                        text = greetingText.value,
                        onValueChange = {
                            greetingText.value = it
                            spf.assistantGreetingText = it
                        },
                        placeholder = { GreyLabel(Str(R.string.assistant_greeting_hint)) },
                    )
                }
            )
        }

        LabeledRow(
            R.string.assistant_greeting,
            content = {
                val C = G.palette
                RowVCenterSpaced(4) {
                    if (greetingMode.intValue == 1) {
                        StrokeButton(
                            label = greetingText.value.ifBlank { Str(R.string.assistant_greeting_set_message) },
                            color = C.textGrey,
                        ) {
                            textPopup.value = true
                        }
                    } else if (greetingMode.intValue == 2) {
                        val fileLabel = greetingUri.value
                            .takeIf { it.isNotBlank() }
                            ?.let { runCatching { Uri.parse(it).lastPathSegment }.getOrNull() }
                            ?: Str(R.string.assistant_greeting_choose_file)
                        StrokeButton(
                            label = fileLabel,
                            color = C.textGrey,
                        ) {
                            FileChooser.popupRead(
                                InitFile(filename = "greeting", mimeType = arrayOf("audio/*")),
                            ) { uri ->
                                uri?.let {
                                    runCatching {
                                        ctx.contentResolver.takePersistableUriPermission(
                                            it, Intent.FLAG_GRANT_READ_URI_PERMISSION
                                        )
                                    }
                                    greetingUri.value = it.toString()
                                    spf.assistantGreetingUri = it.toString()
                                }
                            }
                        }
                    }
                    ComboBox(greetingOptions, greetingMode.intValue)
                }
            }
        )

        // Overflow answering for calls no Assistant rule took.
        val overflowSeconds = listOf(0, 10, 15, 20, 30, 60)
        val overflowIdx = remember {
            mutableIntStateOf(
                overflowSeconds.indexOf(spf.overflowAnswerDelaySec).coerceAtLeast(0)
            )
        }
        val overflowOptions = remember {
            ctx.resources.getStringArray(R.array.assistant_overflow_list).mapIndexed { index, label ->
                LabelItem(
                    label = label,
                    onClick = {
                        overflowIdx.intValue = index
                        spf.overflowAnswerDelaySec = overflowSeconds[index]
                    }
                )
            }
        }
        LabeledRow(
            R.string.assistant_overflow_title,
            content = {
                ComboBox(overflowOptions, overflowIdx.intValue)
            }
        )

        val assistantToast = remember { mutableStateOf(spf.assistantToast) }
        LabeledRow(
            R.string.assistant_toast,
            content = {
                SwitchBox(assistantToast.value) { on ->
                    assistantToast.value = on
                    spf.assistantToast = on
                }
            }
        )

        // Android sandboxes AMCA's prefs/channels, so Call Valet can't flip
        // its switches directly — these buttons open AMCA's exact settings.
        LabeledRow(
            R.string.assistant_amca_title,
            content = {
                val C = G.palette
                RowVCenterSpaced(4) {
                    StrokeButton(
                        label = Str(R.string.assistant_amca_notifications_btn),
                        color = C.textGrey,
                    ) {
                        runCatching {
                            ctx.startActivity(
                                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_APP_PACKAGE, AmcaBridge.AMCA_PACKAGE)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }
                    StrokeButton(
                        label = Str(R.string.assistant_amca_open_btn),
                        color = C.textGrey,
                    ) {
                        ctx.packageManager.getLaunchIntentForPackage(AmcaBridge.AMCA_PACKAGE)?.let {
                            runCatching { ctx.startActivity(it) }
                        }
                    }
                    StrokeButton(
                        label = Str(R.string.grant_all_suite),
                        color = C.textGrey,
                    ) {
                        SuiteGrants.onDone = {
                            Toast.makeText(ctx, "All Walker permissions granted", Toast.LENGTH_SHORT).show()
                        }
                        when {
                            !SuiteGrants.isInstalled(ctx) ->
                                Toast.makeText(ctx, "Install Shizuku first", Toast.LENGTH_LONG).show()
                            !SuiteGrants.isRunning() ->
                                Toast.makeText(ctx, "Shizuku server not running — open Shizuku to start it", Toast.LENGTH_LONG).show()
                            else -> {
                                val started = SuiteGrants.grantAll(ctx)
                                Toast.makeText(
                                    ctx,
                                    if (started) "Granting all Walker permissions…" else "Shizuku grant failed",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        }
                    }
                }
            }
        )
        GreyLabel(Str(R.string.assistant_requires_note))
    }
}

@Composable
fun BlockTypeSummary() {
    val ctx = LocalContext.current
    val spf = spf.BlockType(ctx)
    val C = G.palette

    val selected = remember {
        spf.type
    }

    val icons = remember {
        listOf(
            R.drawable.ic_call_blocked,
            R.drawable.ic_call_miss,
            R.drawable.ic_hang,
            R.drawable.ic_assistant,
        )
    }
    val labels = remember {
        ctx.resources.getStringArray(R.array.block_type_list)
    }

    RowVCenterSpaced(4) {
        Button(
            enabled = false,
            content = {
                RowVCenterSpaced(4) {
                    GreyIcon18(icons[selected])

                    GreyLabel(labels[selected])

                    if (selected == Def.BLOCK_TYPE_ANSWER_AND_HANGUP || selected == Def.BLOCK_TYPE_ASSISTANT) {
                        val delay = remember {
                            spf.delay.toIntOrNull() ?: DEFAULT_HANG_UP_DELAY
                        }

                        GreyLabel("$delay ${Str(R.string.seconds_short)}")
                    }
                }
            }
        )
    }
}