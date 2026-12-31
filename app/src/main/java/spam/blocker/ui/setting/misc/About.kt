@file:OptIn(ExperimentalMaterial3Api::class)

package spam.blocker.ui.setting.misc

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.walker.callvalet.BuildConfig
import spam.blocker.G
import com.walker.callvalet.R
import spam.blocker.ui.widgets.FileChooser
import spam.blocker.ui.widgets.GreyLabel
import spam.blocker.ui.widgets.HtmlText
import spam.blocker.ui.widgets.InitFile
import spam.blocker.ui.widgets.MIME_TEXT
import spam.blocker.ui.widgets.PopupDialog
import spam.blocker.ui.widgets.Str
import spam.blocker.ui.widgets.StrokeButton
import kotlinx.coroutines.launch
import spam.blocker.util.FileUtils.writeDataToUri
import spam.blocker.util.UpdateCheck

const val REPO = "https://github.com/johnwalk61/call-valet"
const val UPSTREAM_REPO = "https://github.com/aj3423/SpamBlocker"
const val AMCA_REPO = "https://github.com/johnwalk61/walker-call-answer"


@Composable
fun About() {
    val C = G.palette
    val ctx = LocalContext.current

    val popupTrigger = rememberSaveable { mutableStateOf(false) }

    if (popupTrigger.value) {
        PopupDialog(
            trigger = popupTrigger,
            content = {

                val tagline = remember {
                    val synonyms = listOf("awesome", "brilliant", "fantastic", "superb", "ace", "neat", "sweet", "stellar", "classy", "wonderful")
                    "Call Valet is really ${synonyms.random()}"
                }

                Text(
                    text = "Call Valet v${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.titleLarge,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(horizontal = 8.dp),
                )
                Text(
                    text = tagline,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(horizontal = 8.dp),
                )
                Image(
                    painter = painterResource(R.drawable.about_walker),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(230.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                )
                Text(
                    text = "Developed by John Walker",
                    style = MaterialTheme.typography.titleSmall,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(horizontal = 8.dp),
                )

                val msg =
                    "<a href=\"https://github.com/johnwalk61/walker-climate/releases/latest\">Walker Climate</a> &emsp;" +
                            "<a href=\"https://github.com/johnwalk61/walker-capsule/releases/latest\">Walker Capsule</a> &emsp;" +
                            "<a href=\"https://github.com/johnwalk61/frig-droid/releases/latest\">FrigDroid</a> &emsp;" +
                            "<a href=\"https://github.com/johnwalk61/walker-call-answer/releases/latest\">Walker Call Answer</a><br><br>" +
                            "${ctx.resources.getString(R.string.version)}:<br>&emsp;${BuildConfig.VERSION_NAME}<br><br>" +
                            "${ctx.resources.getString(R.string.source_code)}:<br>&emsp;<a href=\"$REPO\">$REPO</a><br><br>" +
                            "Fork of <a href=\"$UPSTREAM_REPO\">SpamBlocker</a> by aj3423 (MIT).<br>" +
                            "Assistant answering/recording by <a href=\"$AMCA_REPO\">Walker Call Answer</a> (Apache-2.0 fork of AM Call Assistant) when installed."

                HtmlText(html = msg)

                val scope = rememberCoroutineScope()
                var checking by remember { mutableStateOf(false) }
                var downloading by remember { mutableStateOf(false) }
                var updateInfo by remember { mutableStateOf<UpdateCheck.Info?>(null) }
                val updatePopup = rememberSaveable { mutableStateOf(false) }

                StrokeButton(
                    label = if (checking) Str(R.string.update_checking) else Str(R.string.check_for_updates),
                    color = C.infoBlue,
                    enabled = !checking,
                ) {
                    checking = true
                    scope.launch {
                        val info = UpdateCheck.fetchLatest()
                        checking = false
                        if (info != null && UpdateCheck.isNewer(info.version)) {
                            updateInfo = info
                            updatePopup.value = true
                        } else if (info != null) {
                            Toast.makeText(ctx, R.string.update_latest, Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(ctx, R.string.update_failed, Toast.LENGTH_LONG).show()
                        }
                    }
                }

                if (updatePopup.value) {
                    val info = updateInfo
                    if (info != null) {
                        PopupDialog(
                            trigger = updatePopup,
                            content = {
                                Text(
                                    text = "${Str(R.string.update_available)}: v${info.version}",
                                    style = MaterialTheme.typography.titleMedium,
                                    modifier = Modifier.align(Alignment.CenterHorizontally),
                                )
                                HtmlText(html = info.notes.replace("\n", "<br>"))
                                StrokeButton(
                                    label = if (downloading) Str(R.string.update_downloading)
                                    else Str(R.string.update_install),
                                    color = C.infoBlue,
                                    enabled = !downloading,
                                ) {
                                    downloading = true
                                    scope.launch {
                                        val apk = UpdateCheck.download(ctx, info.apkUrl)
                                        downloading = false
                                        if (apk != null) {
                                            updatePopup.value = false
                                            runCatching {
                                                if (!ctx.packageManager.canRequestPackageInstalls()) {
                                                    ctx.startActivity(
                                                        Intent(
                                                            android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                                            Uri.parse("package:${ctx.packageName}"),
                                                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                    )
                                                } else {
                                                    ctx.startActivity(UpdateCheck.installIntent(ctx, apk))
                                                }
                                            }.onFailure {
                                                Toast.makeText(ctx, R.string.update_failed, Toast.LENGTH_LONG).show()
                                            }
                                        } else {
                                            Toast.makeText(ctx, R.string.update_failed, Toast.LENGTH_LONG).show()
                                        }
                                    }
                                }
                            }
                        )
                    }
                }
            }
        )
    }

    StrokeButton(
        label = Str(R.string.about),
        color = C.infoBlue,
        onClick = {
            popupTrigger.value = true
        },
        onLongClick = {
            FileChooser.popupWrite(
                init = InitFile(
                    filename = "SpamBlocker.log",
                    mimeType = MIME_TEXT,
                ),
                onResult = { uri ->
                    uri?.let{
                        writeDataToUri(ctx, uri, Logcat.collect().toByteArray())
                    }
                }
            )
        }
    )
}

@Composable
fun VersionSummary() {
    GreyLabel("v${BuildConfig.VERSION_NAME}")
}