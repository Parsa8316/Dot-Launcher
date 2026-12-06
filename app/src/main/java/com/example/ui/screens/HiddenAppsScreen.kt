package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.AppInfo
import com.example.model.LauncherUiState
import com.example.ui.components.DotAppIconBadge
import com.example.ui.components.DotIconButton
import com.example.ui.components.DotPatternDivider
import com.example.ui.components.DotSectionHeader

@Composable
fun HiddenAppsScreen(
    uiState: LauncherUiState,
    getCachedIcon: (String) -> ImageBitmap?,
    loadIcon: suspend (AppInfo) -> ImageBitmap?,
    onHideApp: (AppInfo) -> Unit,
    onUnhideApp: (AppInfo) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onBack)

    val hiddenSet = uiState.preferences.hiddenPackages
    val hiddenApps = remember(uiState.allApps, hiddenSet) {
        uiState.allApps.filter { it.packageName in hiddenSet }
    }
    val visibleApps = remember(uiState.allApps, hiddenSet) {
        uiState.allApps.filter { it.packageName !in hiddenSet }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .testTag("hidden_apps_screen")
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .align(Alignment.TopCenter)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DotIconButton(
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.settings_back_cd),
                    onClick = onBack,
                    testTag = "hidden_apps_back_button"
                )
                Text(
                    text = stringResource(R.string.hidden_apps_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }

            DotPatternDivider(
                modifier = Modifier.padding(horizontal = 20.dp),
                color = MaterialTheme.colorScheme.outlineVariant
            )

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item(key = "header_hidden") {
                    DotSectionHeader(title = stringResource(R.string.hidden_apps_section_hidden))
                }

                if (hiddenApps.isEmpty()) {
                    item(key = "empty_hidden") {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.hidden_apps_empty),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = stringResource(R.string.hidden_apps_empty_hint),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                } else {
                    items(
                        items = hiddenApps,
                        key = { "hidden_${it.componentKey}" }
                    ) { app ->
                        HiddenAppManageRow(
                            app = app,
                            isHidden = true,
                            monochromeIcons = uiState.preferences.monochromeIcons,
                            iconPackKey = uiState.preferences.selectedIconPackPackage,
                            getCachedIcon = getCachedIcon,
                            loadIcon = loadIcon,
                            onAction = { onUnhideApp(app) }
                        )
                    }
                }

                if (visibleApps.isNotEmpty()) {
                    item(key = "header_visible") {
                        DotSectionHeader(
                            title = stringResource(R.string.hidden_apps_section_visible),
                            accentDot = false
                        )
                    }
                    items(
                        items = visibleApps,
                        key = { "visible_${it.componentKey}" }
                    ) { app ->
                        HiddenAppManageRow(
                            app = app,
                            isHidden = false,
                            monochromeIcons = uiState.preferences.monochromeIcons,
                            iconPackKey = uiState.preferences.selectedIconPackPackage,
                            getCachedIcon = getCachedIcon,
                            loadIcon = loadIcon,
                            onAction = { onHideApp(app) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HiddenAppManageRow(
    app: AppInfo,
    isHidden: Boolean,
    monochromeIcons: Boolean,
    iconPackKey: String?,
    getCachedIcon: (String) -> ImageBitmap?,
    loadIcon: suspend (AppInfo) -> ImageBitmap?,
    onAction: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("hidden_manage_${app.packageName}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            DotAppIconBadge(
                app = app,
                getCachedIcon = getCachedIcon,
                loadIcon = loadIcon,
                monochrome = monochromeIcons,
                size = 42.dp,
                iconPackKey = iconPackKey
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = app.label,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = app.packageName,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            OutlinedButton(
                onClick = onAction,
                border = BorderStroke(
                    1.dp,
                    if (isHidden) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outline
                ),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.testTag(
                    if (isHidden) "unhide_${app.packageName}" else "hide_${app.packageName}"
                )
            ) {
                Text(
                    text = stringResource(
                        if (isHidden) R.string.hidden_apps_unhide_button else R.string.hidden_apps_hide_button
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isHidden) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}
