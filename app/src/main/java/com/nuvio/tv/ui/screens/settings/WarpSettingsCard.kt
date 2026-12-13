@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.settings

import android.view.KeyEvent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.warp.WarpManager
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlinx.coroutines.launch

/** NuvioWarped: Cloudflare WARP section of Settings › Advanced. */
@Composable
internal fun WarpSettingsCard(modifier: Modifier = Modifier) {
    val status by WarpManager.status.collectAsStateWithLifecycle()
    var enabled by remember { mutableStateOf(WarpManager.isEnabled) }
    var playback by remember { mutableStateOf(WarpManager.isPlaybackEnabled) }
    var bypass by remember { mutableStateOf(WarpManager.bypassHosts.joinToString(", ")) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    var showBypassDialog by remember { mutableStateOf(false) }
    var showLog by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val stateText = when (status.state) {
        WarpManager.State.OFF -> stringResource(R.string.warp_state_off)
        WarpManager.State.CONNECTING -> stringResource(R.string.warp_state_connecting)
        WarpManager.State.ON -> stringResource(R.string.warp_state_on)
        WarpManager.State.FAILED -> stringResource(R.string.warp_state_failed)
    }

    SettingsGroupCard(
        modifier = modifier,
        title = stringResource(R.string.warp_title),
        subtitle = stringResource(R.string.warp_subtitle)
    ) {
        SettingsToggleRow(
            title = stringResource(R.string.warp_enable),
            subtitle = if (status.detail.isNotEmpty()) "$stateText: ${status.detail}" else stateText,
            checked = enabled,
            onToggle = {
                enabled = !enabled
                testResult = null
                WarpManager.setEnabled(enabled)
            }
        )
        SettingsToggleRow(
            title = stringResource(R.string.warp_playback),
            subtitle = stringResource(R.string.warp_playback_subtitle),
            checked = playback,
            enabled = enabled,
            onToggle = {
                playback = !playback
                WarpManager.setPlaybackEnabled(playback)
            }
        )
        SettingsActionRow(
            title = stringResource(R.string.warp_test),
            subtitle = stringResource(R.string.warp_test_subtitle),
            value = when {
                testing -> stringResource(R.string.warp_testing)
                else -> testResult
            },
            enabled = enabled && !testing,
            onClick = {
                if (status.state == WarpManager.State.FAILED) WarpManager.restart()
                testing = true
                scope.launch {
                    testResult = WarpManager.test().fold({ it }, { it.message ?: it.javaClass.simpleName })
                    testing = false
                }
            }
        )
        SettingsActionRow(
            title = stringResource(R.string.warp_bypass),
            subtitle = bypass.ifBlank { stringResource(R.string.warp_bypass_subtitle) },
            onClick = { showBypassDialog = true }
        )
        SettingsActionRow(
            title = stringResource(R.string.warp_log),
            subtitle = stringResource(R.string.warp_log_subtitle),
            onClick = { showLog = true }
        )
    }

    if (showBypassDialog) {
        WarpBypassDialog(
            current = bypass,
            onDismiss = { showBypassDialog = false },
            onSave = {
                WarpManager.setBypassHosts(it)
                bypass = WarpManager.bypassHosts.joinToString(", ")
                showBypassDialog = false
            }
        )
    }
    if (showLog) {
        WarpLogDialog(onDismiss = { showLog = false })
    }
}

@Composable
private fun WarpBypassDialog(current: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var value by remember(current) { mutableStateOf(current) }
    var focused by remember { mutableStateOf(false) }
    val inputFocus = remember { FocusRequester() }
    val shape = RoundedCornerShape(10.dp)

    NuvioDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.warp_bypass),
        subtitle = stringResource(R.string.warp_bypass_dialog_subtitle),
        width = 700.dp
    ) {
        Card(
            onClick = { inputFocus.requestFocus() },
            modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused || it.hasFocus },
            colors = CardDefaults.colors(
                containerColor = NuvioTheme.colors.BackgroundElevated,
                focusedContainerColor = NuvioTheme.colors.BackgroundElevated
            ),
            border = CardDefaults.border(
                border = Border(BorderStroke(NuvioTheme.spacing.hairline, NuvioTheme.colors.Border), shape = shape),
                focusedBorder = Border(NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs), shape = shape)
            ),
            shape = CardDefaults.shape(shape),
            scale = CardDefaults.scale(focusedScale = 1f)
        ) {
            Box(modifier = Modifier.padding(horizontal = 14.dp, vertical = NuvioTheme.spacing.md)) {
                BasicTextField(
                    value = value,
                    onValueChange = { value = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(inputFocus)
                        .onKeyEvent { event ->
                            event.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_CENTER &&
                                event.nativeKeyEvent.action == KeyEvent.ACTION_DOWN
                        },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = NuvioTheme.colors.TextPrimary),
                    cursorBrush = SolidColor(
                        if (focused) NuvioTheme.colors.Primary else androidx.compose.ui.graphics.Color.Transparent
                    ),
                    decorationBox = { inner ->
                        if (value.isBlank()) {
                            Text(
                                text = "example.com, cdn.example.net",
                                style = MaterialTheme.typography.bodyMedium,
                                color = NuvioTheme.colors.TextTertiary
                            )
                        }
                        inner()
                    }
                )
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.colors(
                    containerColor = NuvioTheme.colors.BackgroundElevated,
                    contentColor = NuvioTheme.colors.TextPrimary
                )
            ) { Text(stringResource(R.string.action_cancel)) }
            Spacer(modifier = Modifier.width(NuvioTheme.spacing.sm))
            Button(
                onClick = { onSave(value) },
                colors = ButtonDefaults.colors(
                    containerColor = NuvioTheme.colors.BackgroundCard,
                    contentColor = NuvioTheme.colors.TextPrimary
                )
            ) { Text(stringResource(R.string.action_save)) }
        }
    }
}

@Composable
private fun WarpLogDialog(onDismiss: () -> Unit) {
    val text = remember { WarpManager.logText().ifBlank { "—" } }
    val scroll = rememberScrollState()
    val focus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        scroll.scrollTo(scroll.maxValue)
        runCatching { focus.requestFocus() }
    }

    NuvioDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.warp_log),
        width = 900.dp
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 420.dp)
                .focusRequester(focus)
                .focusable()
                .onKeyEvent { event ->
                    if (event.nativeKeyEvent.action != KeyEvent.ACTION_DOWN) return@onKeyEvent false
                    when (event.nativeKeyEvent.keyCode) {
                        KeyEvent.KEYCODE_DPAD_UP -> { scope.launch { scroll.scrollByAnimated(-240f) }; true }
                        KeyEvent.KEYCODE_DPAD_DOWN -> { scope.launch { scroll.scrollByAnimated(240f) }; true }
                        else -> false
                    }
                }
                .verticalScroll(scroll)
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = NuvioTheme.colors.TextSecondary
            )
        }
    }
}

private suspend fun androidx.compose.foundation.ScrollState.scrollByAnimated(delta: Float) {
    animateScrollTo((value + delta.toInt()).coerceIn(0, maxValue))
}
