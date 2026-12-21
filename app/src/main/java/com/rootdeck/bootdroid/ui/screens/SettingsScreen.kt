package com.rootdeck.bootdroid.ui.screens

import android.content.Intent
import android.widget.Toast
import androidx.core.net.toUri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rootdeck.bootdroid.AppSettingsState
import com.rootdeck.bootdroid.update.ReleaseInfo
import com.rootdeck.bootdroid.update.UpdateChannel
import com.rootdeck.bootdroid.update.UpdateCheckResult

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: AppSettingsState,
    updateState: UpdateCheckResult,
    onAutoCheckChanged: (Boolean) -> Unit,
    onChannelSelected: (UpdateChannel) -> Unit,
    onCheckUpdatesClick: () -> Unit,
    onInstallUpdateClick: (ReleaseInfo) -> Unit,
    onDefaultModeSelected: (String) -> Unit,
    onDefaultReadOnlyChanged: (Boolean) -> Unit,
    onOpenLogBuffer: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val isUpdateBusy = updateState is UpdateCheckResult.Checking ||
        updateState is UpdateCheckResult.Downloading

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text("Settings", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 600.dp)
                    .padding(16.dp)
                    .testTag("settings_screen"),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
            item {
                Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "UPDATES",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.height(10.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Auto-check for updates", fontWeight = FontWeight.Medium)
                            Switch(
                                checked = settings.autoCheckUpdates,
                                onCheckedChange = onAutoCheckChanged
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        Text("Update Channel", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(modifier = Modifier.height(6.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            UpdateChannel.entries.forEach { channel ->
                                FilterChip(
                                    selected = settings.updateChannel == channel,
                                    onClick = { onChannelSelected(channel) },
                                    label = { Text(channel.label) }
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        Button(
                            onClick = onCheckUpdatesClick,
                            enabled = !isUpdateBusy,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("check_updates_button"),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Icon(Icons.Filled.SystemUpdate, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Check for updates")
                        }

                        Spacer(modifier = Modifier.height(8.dp))
                        when (updateState) {
                            is UpdateCheckResult.Idle -> Unit
                            is UpdateCheckResult.Checking -> Text(
                                "Checking GitHub releases...",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            is UpdateCheckResult.UpToDate -> Text(
                                "Up to date (v${updateState.currentVersion})",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.primary
                            )
                            is UpdateCheckResult.Available -> {
                                Column {
                                    Text(
                                        "Update available: ${updateState.release.tagName}",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    OutlinedButton(onClick = { onInstallUpdateClick(updateState.release) }) {
                                        Text("Download & Verify APK")
                                    }
                                }
                            }
                            is UpdateCheckResult.Downloading -> Text(
                                "Downloading ${updateState.tagName}... ${updateState.progressPercent}%",
                                fontSize = 12.sp
                            )
                            is UpdateCheckResult.ReadyToInstall -> Text(
                                "Signature verified. Installer launched.",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.primary
                            )
                            is UpdateCheckResult.Error -> Text(
                                updateState.message,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }

            item {
                Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "USB MOUNT DEFAULTS",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.height(10.dp))

                        Text("Default USB mode", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(modifier = Modifier.height(6.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = settings.defaultEmulationMode == "MASS_STORAGE",
                                onClick = { onDefaultModeSelected("MASS_STORAGE") },
                                label = { Text("USB Drive") }
                            )
                            FilterChip(
                                selected = settings.defaultEmulationMode == "CD_ROM",
                                onClick = { onDefaultModeSelected("CD_ROM") },
                                label = { Text("CD-ROM") }
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Default read-only", fontWeight = FontWeight.Medium)
                            Switch(
                                checked = settings.defaultReadOnly,
                                onCheckedChange = onDefaultReadOnlyChanged
                            )
                        }
                    }
                }
            }

            item {
                Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        OutlinedButton(
                            onClick = onOpenLogBuffer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("open_log_buffer_button"),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Icon(Icons.Filled.Terminal, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Logs Buffer")
                        }

                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = {
                                val intent = Intent(
                                    Intent.ACTION_VIEW,
                                    "https://github.com/Official-RootDeck/BootDroid/issues".toUri()
                                )
                                runCatching { context.startActivity(intent) }.onFailure {
                                    Toast.makeText(context, "No browser app found", Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("report_bug_button"),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Icon(Icons.Filled.BugReport, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Report a bug")
                        }
                    }
                }
            }
            }
        }
    }
}
