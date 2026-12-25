package com.homesyncer.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.homesyncer.app.ui.theme.Accent
import com.homesyncer.app.ui.theme.AccentDark
import com.homesyncer.app.ui.theme.Bad
import com.homesyncer.app.ui.theme.Bg
import com.homesyncer.app.ui.theme.Border
import com.homesyncer.app.ui.theme.Card
import com.homesyncer.app.ui.theme.Good
import com.homesyncer.app.ui.theme.TextPrimary
import com.homesyncer.app.ui.theme.TextSecondary
import com.homesyncer.app.ui.theme.Warn
import com.homesyncer.app.util.ServerUrl
import kotlinx.coroutines.delay
import java.text.NumberFormat

private enum class CenterTone { GOOD, WARN, BAD, NEUTRAL }

@Composable
fun HomeScreen(
    vm: AppViewModel,
    onOpenSettings: () -> Unit,
    onRequestPermissions: () -> Unit
) {
    val activeServer by vm.activeServer.collectAsStateWithLifecycle()
    val state by vm.activeState.collectAsStateWithLifecycle()
    val counts by vm.activeCounts.collectAsStateWithLifecycle()
    val pending by vm.pendingCount.collectAsStateWithLifecycle()
    val permissions by vm.permissions.collectAsStateWithLifecycle()

    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(15_000)
            now = System.currentTimeMillis()
        }
    }

    val server = activeServer
    val revoked = state?.revoked == true
    val paused = state?.paused == true && !revoked
    val hasError = state?.lastError != null && !revoked && !paused

    val statusLabel: String
    val statusColor: Color
    when {
        server == null -> {
            statusLabel = "No server"
            statusColor = Bad
        }
        revoked -> {
            statusLabel = "Disconnected"
            statusColor = Bad
        }
        paused -> {
            statusLabel = "Paused"
            statusColor = Warn
        }
        hasError -> {
            statusLabel = "Sync error"
            statusColor = Bad
        }
        state == null || state?.deviceId == null -> {
            statusLabel = "Connecting…"
            statusColor = Warn
        }
        else -> {
            statusLabel = "Connected"
            statusColor = Good
        }
    }
    val centerTitle: String
    val centerSubtitle: String
    val centerTone: CenterTone
    val centerIcon: ImageVector
    var actionLabel: String? = null
    var action: (() -> Unit)? = null

    when {
        server == null -> {
            centerTitle = "No PC configured"
            centerSubtitle = "Add your PC's Tailscale address in Settings."
            centerTone = CenterTone.NEUTRAL
            centerIcon = Icons.Default.Warning
            actionLabel = "Open Settings"
            action = onOpenSettings
        }
        revoked -> {
            centerTitle = "Device forgotten"
            centerSubtitle = "The PC removed this phone. Connect again to resume syncing."
            centerTone = CenterTone.BAD
            centerIcon = Icons.Default.Warning
            actionLabel = "Connect again"
            action = { vm.reconnect() }
        }
        paused -> {
            centerTitle = "Paused"
            centerSubtitle = "Syncing is paused from the PC's Devices page."
            centerTone = CenterTone.WARN
            centerIcon = Icons.Default.Warning
            action = null
        }
        hasError -> {
            centerTitle = "Couldn't finish syncing"
            centerSubtitle = state?.lastError ?: "Make sure Tailscale and the server are running."
            centerTone = CenterTone.BAD
            centerIcon = Icons.Default.Warning
            actionLabel = "Try again"
            action = { vm.requestSync(replace = true) }
        }
        state == null || state?.deviceId == null -> {
            centerTitle = "Connecting…"
            centerSubtitle = "Registering this phone with your PC."
            centerTone = CenterTone.NEUTRAL
            centerIcon = Icons.Default.Refresh
        }
        pending > 0 -> {
            centerTitle = "Syncing…"
            centerSubtitle = "$pending item${if (pending == 1) "" else "s"} waiting to upload"
            centerTone = CenterTone.NEUTRAL
            centerIcon = Icons.Default.Refresh
        }
        state?.lastSyncAt == null -> {
            centerTitle = "Up to date"
            centerSubtitle = "Runs automatically in the background"
            centerTone = CenterTone.GOOD
            centerIcon = Icons.Default.Check
        }
        else -> {
            centerTitle = "Up to date"
            centerSubtitle = "Last synced ${relativeTime(state?.lastSyncAt, now)}"
            centerTone = CenterTone.GOOD
            centerIcon = Icons.Default.Check
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Bg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Accent),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = null,
                    tint = AccentDark,
                    modifier = Modifier.size(24.dp)
                )
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text = "Home Syncer",
                color = TextPrimary,
                fontSize = 21.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.weight(1f))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = Card,
                border = BorderStroke(1.dp, Border)
            ) {
                IconButton(onClick = onOpenSettings, modifier = Modifier.size(42.dp)) {
                    Icon(
                        imageVector = Icons.Default.Settings,
                        contentDescription = "Settings",
                        tint = TextSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
        ) {
            Spacer(Modifier.height(18.dp))

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = Card,
                border = BorderStroke(1.dp, Border)
            ) {
                Column(Modifier.padding(horizontal = 18.dp, vertical = 17.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(statusColor)
                        )
                        Spacer(Modifier.width(9.dp))
                        Text(
                            text = statusLabel,
                            color = statusColor,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = server?.let { ServerUrl.host(it.url) } ?: "No server configured",
                        color = TextSecondary,
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            val toneColor = when (centerTone) {
                CenterTone.GOOD -> Good
                CenterTone.WARN -> Warn
                CenterTone.BAD -> Bad
                CenterTone.NEUTRAL -> Accent
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = Card,
                border = BorderStroke(1.dp, Border)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 30.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .clip(CircleShape)
                            .background(toneColor.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = centerIcon,
                            contentDescription = null,
                            tint = toneColor,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = centerTitle,
                        color = TextPrimary,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = centerSubtitle,
                        color = TextSecondary,
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                        lineHeight = 19.sp
                    )
                    if (actionLabel != null && action != null) {
                        Spacer(Modifier.height(10.dp))
                        TextButton(onClick = action) {
                            Text(
                                text = actionLabel,
                                color = Accent,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }

            if (!permissions.anyAccess || permissions.isPartial) {
                Spacer(Modifier.height(14.dp))
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    color = Card,
                    border = BorderStroke(1.dp, Border)
                ) {
                    Column(Modifier.padding(18.dp)) {
                        Text(
                            text = if (!permissions.anyAccess) {
                                "Media access is off"
                            } else {
                                "Only selected items are shared"
                            },
                            color = TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(Modifier.height(5.dp))
                        Text(
                            text = if (!permissions.anyAccess) {
                                "Allow photos, videos and audio so Home Syncer can back them up. Nothing is deleted."
                            } else {
                                "Allow full media access so new photos, videos and audio can sync automatically."
                            },
                            color = TextSecondary,
                            fontSize = 12.sp,
                            lineHeight = 17.sp
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = if (!permissions.anyAccess) "Allow access" else "Allow full access",
                            color = Accent,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(onClick = onRequestPermissions)
                                .padding(vertical = 4.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            val countMap = counts.associate { it.mediaType to it.count }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                StatCard(
                    value = countMap["photo"] ?: 0,
                    label = "Photos",
                    modifier = Modifier.weight(1f)
                )
                StatCard(
                    value = countMap["video"] ?: 0,
                    label = "Videos",
                    modifier = Modifier.weight(1f)
                )
                StatCard(
                    value = countMap["audio"] ?: 0,
                    label = "Audio",
                    modifier = Modifier.weight(1f)
                )
            }
        }

        Text(
            text = "Runs automatically in the background — nothing to open or check",
            color = TextSecondary,
            fontSize = 12.sp,
            textAlign = TextAlign.Center,
            lineHeight = 17.sp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp, bottom = 14.dp)
        )
    }
}

@Composable
private fun StatCard(value: Int, label: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = Card,
        border = BorderStroke(1.dp, Border)
    ) {
        Column(
            modifier = Modifier.padding(vertical = 16.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = NumberFormat.getIntegerInstance().format(value),
                color = TextPrimary,
                fontSize = 21.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = label,
                color = TextSecondary,
                fontSize = 12.sp
            )
        }
    }
}

internal fun relativeTime(timestamp: Long?, now: Long): String {
    if (timestamp == null) return "never"
    val seconds = ((now - timestamp) / 1000).coerceAtLeast(0)
    return when {
        seconds < 10 -> "just now"
        seconds < 60 -> "$seconds seconds ago"
        seconds < 120 -> "1 minute ago"
        seconds < 3600 -> "${seconds / 60} minutes ago"
        seconds < 7200 -> "1 hour ago"
        seconds < 86_400 -> "${seconds / 3600} hours ago"
        seconds < 172_800 -> "1 day ago"
        else -> "${seconds / 86_400} days ago"
    }
}
