package com.homesyncer.app.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.homesyncer.app.BuildConfig
import com.homesyncer.app.network.ApiException
import com.homesyncer.app.network.HomeSyncerApi
import com.homesyncer.app.network.RemoteActionDto
import com.homesyncer.app.sync.NotificationAction
import com.homesyncer.app.sync.RemoteActionNotifications
import com.homesyncer.app.ui.theme.HomeSyncerTheme
import com.homesyncer.app.tor.TorLease
import com.homesyncer.app.tor.TorManager
import com.homesyncer.app.ui.theme.Accent
import com.homesyncer.app.ui.theme.Bg
import com.homesyncer.app.ui.theme.Border
import com.homesyncer.app.ui.theme.Card
import com.homesyncer.app.ui.theme.TextPrimary
import com.homesyncer.app.ui.theme.TextSecondary
import com.homesyncer.app.util.ServerUrl
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "HomeSyncerAction"

class RemoteActionActivity : ComponentActivity() {
    private var request: NotificationAction? = null
    private var busy by mutableStateOf(false)
    private var error by mutableStateOf<String?>(null)
    private var apps: List<LaunchableApp> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        request = RemoteActionNotifications.readNotificationIntent(intent)
        val current = request
        if (current == null) {
            finish()
            return
        }
        if (current.action.type == "launch_app") apps = launchableApps()

        setContent {
            HomeSyncerTheme {
                RemoteActionReviewScreen(
                    action = current.action,
                    apps = apps,
                    busy = busy,
                    error = error,
                    onContinue = { app -> continueAction(current, app) },
                    onDecline = { decline(current) }
                )
            }
        }
    }

    private fun launchableApps(): List<LaunchableApp> {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return packageManager.queryIntentActivities(launcher, 0)
            .mapNotNull { resolved ->
                val info = resolved.activityInfo ?: return@mapNotNull null
                if (info.packageName == packageName) return@mapNotNull null
                LaunchableApp(
                    label = resolved.loadLabel(packageManager).toString(),
                    packageName = info.packageName
                )
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }

    private fun continueAction(request: NotificationAction, app: LaunchableApp?) {
        if (busy) return
        busy = true
        error = null
        lifecycleScope.launch {
            try {
                val actionIntent = createIntent(request, app)
                startActivity(actionIntent)
                try {
                    withContext(NonCancellable) {
                        updateStatus(request, "handed_off", "opened on phone")
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "action_ack_failed id=${request.action.id}", e)
                }
                finish()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ActivityNotFoundException) {
                reportFailure(request, "no compatible app is installed")
                Toast.makeText(
                    this@RemoteActionActivity,
                    "There is no installed app for this action.",
                    Toast.LENGTH_LONG
                ).show()
                finish()
            } catch (e: ApiException) {
                Log.w(TAG, "action_api_failed id=${request.action.id} code=${e.code}", e)
                if (e.code == 404 && request.action.type == "open_file") {
                    reportFailure(request, "Library file no longer available")
                    Toast.makeText(
                        this@RemoteActionActivity,
                        "That Library file is no longer available.",
                        Toast.LENGTH_LONG
                    ).show()
                    finish()
                } else {
                    error = "Couldn't reach the PC or download the file. Try again."
                    busy = false
                }
            } catch (e: Exception) {
                Log.w(TAG, "action_failed id=${request.action.id} type=${request.action.type}", e)
                error = "Couldn't prepare this action. Check the connection and try again."
                busy = false
            }
        }
    }

    private suspend fun createIntent(
        request: NotificationAction,
        app: LaunchableApp?
    ): Intent {
        val action = request.action
        return when (action.type) {
            "open_url" -> {
                val url = action.payload.url ?: throw IllegalArgumentException("missing URL")
                val uri = Uri.parse(url)
                require(uri.scheme == "http" || uri.scheme == "https")
                require(!uri.host.isNullOrBlank() && uri.userInfo == null)
                Intent.createChooser(Intent(Intent.ACTION_VIEW, uri), "Open link with")
            }
            "launch_app" -> {
                val selected = app ?: throw IllegalArgumentException("choose an app")
                packageManager.getLaunchIntentForPackage(selected.packageName)
                    ?: throw ActivityNotFoundException("app is no longer available")
            }
            "share_text" -> {
                val text = action.payload.text?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("missing text")
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, text)
                }
                Intent.createChooser(send, "Share with")
            }
            "compose_message" -> {
                val recipient = action.payload.recipient?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("missing recipient")
                val text = action.payload.text?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("missing message")
                Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", recipient, null)).apply {
                    putExtra("sms_body", text)
                }
            }
            "open_file" -> openLibraryFile(request)
            else -> throw IllegalArgumentException("unsupported remote action")
        }
    }

    private suspend fun openLibraryFile(request: NotificationAction): Intent {
        val action = request.action
        val fileId = action.payload.fileId?.takeIf { it > 0 }
            ?: throw IllegalArgumentException("missing file id")
        val directory = File(cacheDir, "remote-actions").apply { mkdirs() }
        directory.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000L }
            ?.forEach { it.delete() }
        val extension = action.payload.fileName
            ?.substringAfterLast('.', "")
            ?.takeIf { it.matches(Regex("[A-Za-z0-9]{1,10}")) }
            ?.let { ".$it" }
            .orEmpty()
        val file = File(directory, "action-${action.id}-${System.currentTimeMillis()}$extension")
        withApi(request.serverUrl) {
            api -> api.downloadFile(fileId, file, action.payload.size)
        }
        val mime = action.payload.mimeType
            ?.takeIf { it.matches(Regex("[A-Za-z0-9.+-]+/[A-Za-z0-9.+-]+")) }
            ?: "application/octet-stream"
        val uri = FileProvider.getUriForFile(
            this,
            "${BuildConfig.APPLICATION_ID}.remote-actions",
            file
        )
        val view = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(view, "Open file with")
    }

    private fun decline(request: NotificationAction) {
        if (busy) return
        busy = true
        error = null
        lifecycleScope.launch {
            try {
                updateStatus(request, "declined", "declined on phone")
                finish()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't tell the PC this action was declined. Try again."
                busy = false
            }
        }
    }

    private suspend fun reportFailure(request: NotificationAction, detail: String) {
        runCatching { updateStatus(request, "failed", detail) }
            .onFailure { Log.w(TAG, "action_failure_report_failed id=${request.action.id}", it) }
    }

    private suspend fun updateStatus(
        request: NotificationAction,
        status: String,
        detail: String
    ) {
        withApi(request.serverUrl) { api ->
            api.updateRemoteActionStatus(request.deviceId, request.action.id, status, detail)
        }
    }

    private suspend fun <T> withApi(
        serverUrl: String,
        block: suspend (HomeSyncerApi) -> T
    ): T {
        val lease: TorLease? = if (ServerUrl.isOnion(serverUrl)) {
            TorManager.acquire(applicationContext)
        } else {
            null
        }
        return try {
            block(HomeSyncerApi(serverUrl))
        } finally {
            lease?.close()
        }
    }
}

private data class LaunchableApp(val label: String, val packageName: String)

@androidx.compose.runtime.Composable
private fun RemoteActionReviewScreen(
    action: RemoteActionDto,
    apps: List<LaunchableApp>,
    busy: Boolean,
    error: String?,
    onContinue: (LaunchableApp?) -> Unit,
    onDecline: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Bg)
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "Review remote action",
            color = TextPrimary,
            fontSize = 23.sp,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            text = "This request came from your Home Syncer PC. Nothing is sent automatically.",
            color = TextSecondary,
            fontSize = 13.sp,
            lineHeight = 19.sp
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = Card,
            border = androidx.compose.foundation.BorderStroke(1.dp, Border)
        ) {
            Column(Modifier.padding(17.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = action.type.replace('_', ' ').replaceFirstChar { it.uppercase() },
                    color = Accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = actionSummary(action),
                    color = TextPrimary,
                    fontSize = 14.sp,
                    lineHeight = 20.sp
                )
            }
        }
        if (error != null) {
            Text(text = error, color = androidx.compose.ui.graphics.Color(0xFFE07A6B), fontSize = 13.sp)
        }
        if (action.type == "launch_app") {
            Text("Choose an app on this phone", color = TextSecondary, fontSize = 13.sp)
            if (apps.isEmpty()) {
                Text("No launchable apps were found.", color = TextSecondary, fontSize = 13.sp)
            } else {
                apps.forEach { app ->
                    TextButton(
                        onClick = { onContinue(app) },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(app.label, color = TextPrimary)
                    }
                }
            }
        } else {
            Button(
                onClick = { onContinue(null) },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = Accent)
            ) {
                Text(if (busy) "Working…" else "Continue", color = Bg)
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            TextButton(onClick = onDecline, enabled = !busy) {
                Text("Decline", color = TextSecondary)
            }
        }
    }
}

private fun actionSummary(action: RemoteActionDto): String = when (action.type) {
    "open_url" -> action.payload.url ?: "No URL provided"
    "launch_app" -> "Choose a launchable app from the list on this phone."
    "share_text" -> action.payload.text ?: "No text provided"
    "compose_message" -> "To: ${action.payload.recipient.orEmpty()}\n\n${action.payload.text.orEmpty()}"
    "open_file" -> "${action.payload.fileName ?: "Library file"} (${action.payload.size ?: 0} bytes)"
    else -> "Unsupported action"
}
