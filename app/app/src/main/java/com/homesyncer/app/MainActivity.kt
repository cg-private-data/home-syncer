package com.homesyncer.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.homesyncer.app.sync.MediaPermissions
import com.homesyncer.app.sync.RemoteActionNotifications
import com.homesyncer.app.ui.AppViewModel
import com.homesyncer.app.ui.HomeScreen
import com.homesyncer.app.ui.SettingsScreen
import com.homesyncer.app.ui.theme.Accent
import com.homesyncer.app.ui.theme.AccentDark
import com.homesyncer.app.ui.theme.Bg
import com.homesyncer.app.ui.theme.Border
import com.homesyncer.app.ui.theme.Card
import com.homesyncer.app.ui.theme.Good
import com.homesyncer.app.ui.theme.HomeSyncerTheme
import com.homesyncer.app.ui.theme.TextPrimary
import com.homesyncer.app.ui.theme.TextSecondary

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContent {
            HomeSyncerTheme {
                AppRoot(vm)
            }
        }
    }
}

@Composable
private fun AppRoot(vm: AppViewModel) {
    val context = LocalContext.current
    val permissions by vm.permissions.collectAsStateWithLifecycle()
    val onboardingSeen by vm.onboardingSeen.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    var screen by rememberSaveable { mutableStateOf("home") }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        vm.requestSync()
    }
    val requestPermissions = {
        launcher.launch(MediaPermissions.requiredPermissions())
    }
    var notificationPermissionGranted by remember {
        mutableStateOf(RemoteActionNotifications.hasPermission(context))
    }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        notificationPermissionGranted = granted
        vm.requestSync()
    }
    val requestActionNotifications = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            context.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                }
            )
        }
    }

    LaunchedEffect(message) {
        val text = message
        if (text != null) {
            Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
            vm.consumeMessage()
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                vm.refreshPermissions()
                notificationPermissionGranted = RemoteActionNotifications.hasPermission(context)
                // Opening the app is an explicit sync trigger. Replacing a waiting
                // retry clears WorkManager backoff; interrupted chunk uploads resume
                // from the server's received_chunks list on the next run.
                vm.requestSync(replace = true)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val showOnboarding = !onboardingSeen && !permissions.anyAccess
    if (showOnboarding) {
        PermissionOnboarding(
            onAllow = {
                vm.markOnboardingSeen()
                requestPermissions()
            },
            onLater = { vm.markOnboardingSeen() }
        )
    } else {
        when (screen) {
            "settings" -> SettingsScreen(
                vm = vm,
                onBack = { screen = "home" },
                notificationPermissionGranted = notificationPermissionGranted,
                onEnableActionNotifications = requestActionNotifications
            )
            else -> HomeScreen(
                vm = vm,
                onOpenSettings = { screen = "settings" },
                onRequestPermissions = requestPermissions
            )
        }
        BackHandler(enabled = screen == "settings") { screen = "home" }
    }
}

@Composable
private fun PermissionOnboarding(onAllow: () -> Unit, onLater: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Bg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 26.dp)
    ) {
        Spacer(Modifier.weight(1f))
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Accent),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.Refresh,
                contentDescription = null,
                tint = AccentDark,
                modifier = Modifier.size(34.dp)
            )
        }
        Spacer(Modifier.height(22.dp))
        Text(
            text = "Before we start",
            color = TextPrimary,
            fontSize = 27.sp,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = "Home Syncer backs up your photos, videos and audio to your PC automatically in the background — there is nothing to open or check.",
            color = TextSecondary,
            fontSize = 15.sp,
            lineHeight = 22.sp
        )
        Spacer(Modifier.height(22.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(Card)
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(13.dp)
        ) {
            RationaleRow("Read photos, videos and audio on this phone")
            RationaleRow("Copy new items to your own PC over your network or Tor")
            RationaleRow("Never delete or modify your media")
            RationaleRow("Work in the background without opening the app")
        }
        Spacer(Modifier.height(18.dp))
        Text(
            text = "Android will ask for media access next. On Android 14+ you can allow selected items or full access; full access lets new items sync automatically. You can change this later in system settings.",
            color = TextSecondary,
            fontSize = 12.sp,
            lineHeight = 17.sp
        )
        Spacer(Modifier.height(22.dp))
        Button(
            onClick = onAllow,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = Accent,
                contentColor = AccentDark
            )
        ) {
            Text(
                text = "Allow media access",
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        TextButton(
            onClick = onLater,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = "Maybe later",
                color = TextSecondary,
                fontSize = 14.sp
            )
        }
        Spacer(Modifier.weight(1f))
        Text(
            text = "Continues from Home once you allow access",
            color = TextSecondary,
            fontSize = 11.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 18.dp)
        )
    }
}

@Composable
private fun RationaleRow(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(Good.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = null,
                tint = Good,
                modifier = Modifier.size(14.dp)
            )
        }
        Spacer(Modifier.width(11.dp))
        Text(
            text = text,
            color = TextPrimary,
            fontSize = 13.sp,
            lineHeight = 18.sp
        )
    }
}
