package com.homesyncer.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.homesyncer.app.BuildConfig
import com.homesyncer.app.data.ServerEntity
import com.homesyncer.app.ui.theme.Accent
import com.homesyncer.app.ui.theme.Bad
import com.homesyncer.app.ui.theme.Bg
import com.homesyncer.app.ui.theme.Border
import com.homesyncer.app.ui.theme.Card
import com.homesyncer.app.ui.theme.Good
import com.homesyncer.app.ui.theme.Muted
import com.homesyncer.app.ui.theme.TextPrimary
import com.homesyncer.app.ui.theme.TextSecondary
import com.homesyncer.app.util.ServerUrl

@Composable
fun SettingsScreen(
    vm: AppViewModel,
    onBack: () -> Unit,
    notificationPermissionGranted: Boolean,
    onEnableActionNotifications: () -> Unit
) {
    val servers by vm.servers.collectAsStateWithLifecycle()
    val activeServer by vm.activeServer.collectAsStateWithLifecycle()
    val activeState by vm.activeState.collectAsStateWithLifecycle()
    val hiddenIcon by vm.hiddenIcon.collectAsStateWithLifecycle()

    var showAddDialog by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Bg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(40.dp)) {
                Icon(
                    imageVector = Icons.Default.ArrowBack,
                    contentDescription = "Back",
                    tint = TextPrimary,
                    modifier = Modifier.size(22.dp)
                )
            }
            Spacer(Modifier.width(6.dp))
            Text(
                text = "Settings",
                color = TextPrimary,
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        Spacer(Modifier.height(18.dp))
        SectionLabel("SERVER")
        Spacer(Modifier.height(10.dp))
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = Card,
            border = BorderStroke(1.dp, Border)
        ) {
            Column {
                servers.forEachIndexed { index, server ->
                    ServerRow(
                        server = server,
                        isActive = server.url == activeServer?.url,
                        onClick = { vm.switchServer(server.url) }
                    )
                    if (index < servers.lastIndex) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(1.dp)
                                .background(Border)
                        )
                    }
                }
                if (servers.isNotEmpty()) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(Border)
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showAddDialog = true }
                        .padding(horizontal = 18.dp, vertical = 17.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = null,
                        tint = Accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Add another server",
                        color = Accent,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        Spacer(Modifier.height(24.dp))
        SectionLabel("PRIVACY")
        Spacer(Modifier.height(10.dp))
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = Card,
            border = BorderStroke(1.dp, Border)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "Hide app icon",
                        color = TextPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(Modifier.height(5.dp))
                    Text(
                        text = "Removes Home Syncer from your app drawer. Reopen it by dialing *#*#4357#*#* on the phone keypad.",
                        color = TextSecondary,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                }
                Spacer(Modifier.width(12.dp))
                AppSwitch(
                    checked = hiddenIcon,
                    onCheckedChange = { vm.setHideIcon(it) }
                )
            }
        }

        Spacer(Modifier.height(24.dp))
        SectionLabel("REMOTE ACTIONS")
        Spacer(Modifier.height(10.dp))
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = Card,
            border = BorderStroke(1.dp, Border)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "Action notifications",
                        color = TextPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(Modifier.height(5.dp))
                    Text(
                        text = if (notificationPermissionGranted) {
                            "Remote actions from the PC can ask to open an app or pass data. Review each action here before continuing."
                        } else {
                            "Allow notifications to receive and review remote actions from the PC."
                        },
                        color = TextSecondary,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                }
                Spacer(Modifier.width(12.dp))
                if (notificationPermissionGranted) {
                    Text(
                        text = "Enabled",
                        color = Good,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                } else {
                    TextButton(onClick = onEnableActionNotifications) {
                        Text("Enable", color = Accent)
                    }
                }
            }
        }

        Spacer(Modifier.height(24.dp))
        SectionLabel("SYNC")
        Spacer(Modifier.height(10.dp))
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = Card,
            border = BorderStroke(1.dp, Border)
        ) {
            Column {
                SyncRuleRow(
                    label = "Photos",
                    checked = activeState?.rulePhoto ?: true,
                    onCheckedChange = { vm.setSyncRule("photo", it) }
                )
                Box(Modifier.fillMaxWidth().height(1.dp).background(Border))
                SyncRuleRow(
                    label = "Video",
                    checked = activeState?.ruleVideo ?: true,
                    onCheckedChange = { vm.setSyncRule("video", it) }
                )
                Box(Modifier.fillMaxWidth().height(1.dp).background(Border))
                SyncRuleRow(
                    label = "Audio",
                    checked = activeState?.ruleAudio ?: true,
                    onCheckedChange = { vm.setSyncRule("audio", it) }
                )
            }
        }

        Spacer(Modifier.height(44.dp))
        Text(
            text = "Sideloaded build — icon hiding is unavailable on Play Store installs",
            color = Muted,
            fontSize = 11.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 20.dp)
        )
    }

    if (showAddDialog) {
        AddServerDialog(
            onDismiss = { showAddDialog = false },
            onAdd = { raw, onResult -> vm.addServer(raw) { err -> onResult(err) } },
            onDone = { showAddDialog = false }
        )
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        color = TextSecondary,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 1.2.sp
    )
}

@Composable
private fun ServerRow(server: ServerEntity, isActive: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = ServerUrl.displayName(server.url, BuildConfig.DEFAULT_SERVER_URL),
                color = TextPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = ServerUrl.host(server.url),
                color = TextSecondary,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace
            )
        }
        if (isActive) {
            Box(
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(Good)
            )
        }
    }
}

@Composable
private fun SyncRuleRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = TextPrimary,
            fontSize = 16.sp,
            modifier = Modifier.weight(1f)
        )
        AppSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun AppSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        colors = SwitchDefaults.colors(
            checkedThumbColor = Color.White,
            checkedTrackColor = Accent,
            checkedBorderColor = Accent,
            uncheckedThumbColor = Color(0xFFB9B2A7),
            uncheckedTrackColor = Color(0xFF2A2621),
            uncheckedBorderColor = Color(0xFF3A352E)
        )
    )
}

@Composable
private fun AddServerDialog(
    onDismiss: () -> Unit,
    onAdd: (String, (String?) -> Unit) -> Unit,
    onDone: () -> Unit
) {
    var address by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Card,
        titleContentColor = TextPrimary,
        textContentColor = TextSecondary,
        title = {
            Text(
                text = "Add another server",
                fontSize = 19.sp,
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            Column {
                Text(
                    text = "Enter your PC's address. It is saved exactly as typed (host:port or http://host:port).",
                    color = TextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = address,
                    onValueChange = {
                        address = it
                        error = null
                    },
                    singleLine = true,
                    isError = error != null,
                    placeholder = {
                        Text(
                            text = "192.168.10.26:8000",
                            color = Muted,
                            fontFamily = FontFamily.Monospace
                        )
                    },
                    textStyle = androidx.compose.ui.text.TextStyle(
                        color = TextPrimary,
                        fontSize = 15.sp,
                        fontFamily = FontFamily.Monospace
                    ),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Accent,
                        unfocusedBorderColor = Border,
                        errorBorderColor = Bad,
                        cursorColor = Accent,
                        focusedContainerColor = Bg,
                        unfocusedContainerColor = Bg
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                if (error != null) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = error ?: "",
                        color = Bad,
                        fontSize = 12.sp
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onAdd(address) { err ->
                        if (err == null) {
                            error = null
                            onDone()
                        } else {
                            error = err
                        }
                    }
                }
            ) {
                Text("Add", color = Accent, fontWeight = FontWeight.Medium)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = TextSecondary)
            }
        }
    )
}
