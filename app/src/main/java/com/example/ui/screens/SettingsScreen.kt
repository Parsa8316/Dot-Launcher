package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.Wallpaper
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.example.BuildConfig
import com.example.R
import com.example.model.AccentPalette
import com.example.model.AnimationLevel
import com.example.model.DrawerLayoutMode
import com.example.model.HomeGestureAction
import com.example.model.HomeGestureSlot
import com.example.model.IconSizeOption
import com.example.model.LauncherTelemetry
import com.example.model.LauncherUiState
import com.example.model.SwipeDownAction
import com.example.model.ThemeMode
import com.example.model.toLegacySwipeDownAction
import com.example.ui.components.ActionSheetRow
import com.example.ui.components.DotIconButton
import com.example.ui.components.DotPatternDivider
import com.example.ui.components.DotSectionHeader
import com.example.ui.components.DotSegmentedSelector
import com.example.ui.components.DotToggleRow
import com.example.ui.components.GestureActionPickerContent
import com.example.ui.components.GestureAppPickerContent
import com.example.ui.components.gestureActionLabel
import com.example.ui.theme.accentPreviewColor
import com.example.ui.theme.supportsDynamicColor
import java.util.Locale

@Composable
fun SettingsScreen(
    uiState: LauncherUiState,
    telemetry: LauncherTelemetry,
    onBack: () -> Unit,
    onRequestDefaultLauncher: () -> Unit,
    onOpenHomeSettings: () -> Unit,
    onSetThemeMode: (ThemeMode) -> Unit,
    onSetAccentPalette: (AccentPalette) -> Unit,
    onSetUseDynamicColor: (Boolean) -> Unit,
    onSetShowWallpaper: (Boolean) -> Unit,
    onOpenWallpaperPicker: () -> Unit,
    onSetMonochromeIcons: (Boolean) -> Unit,
    onSetShowIconLabels: (Boolean) -> Unit,
    onSetHomeColumns: (Int) -> Unit,
    onSetDrawerLayout: (DrawerLayoutMode) -> Unit,
    onSetDrawerColumns: (Int) -> Unit,
    onSetIconSize: (IconSizeOption) -> Unit,
    onSetShowClock: (Boolean) -> Unit,
    onSetUse24HourClock: (Boolean) -> Unit,
    onSetShowDate: (Boolean) -> Unit,
    onSetAutoFocusSearch: (Boolean) -> Unit,
    onSetSwipeDownAction: (SwipeDownAction) -> Unit,
    onSetAnimationLevel: (AnimationLevel) -> Unit,
    onOpenHiddenApps: () -> Unit,
    onResetSettings: () -> Unit,
    modifier: Modifier = Modifier,
    activeIconPackLabel: String? = null,
    notificationAccessGranted: Boolean = false,
    notificationDotsSupported: Boolean = BuildConfig.NOTIFICATION_DOTS_SUPPORTED,
    onOpenIconPackPicker: () -> Unit = {},
    onSetNotificationDotsEnabled: (Boolean) -> Unit = {},
    onOpenNotificationAccessSettings: () -> Unit = {},
    onExportBackup: () -> Unit = {},
    onImportBackup: () -> Unit = {},
    onSetDockSlotCount: (Int) -> Unit = {},
    dockOverflowCount: Int = 0,
    onOpenDockOverflow: () -> Unit = {},
    onSetGestureAction: (HomeGestureSlot, HomeGestureAction) -> Unit = { slot, action ->
        if (slot == HomeGestureSlot.SWIPE_DOWN) {
            onSetSwipeDownAction(action.toLegacySwipeDownAction())
        }
    },
    onSetGestureAppComponent: (HomeGestureSlot, String?) -> Unit = { _, _ -> }
) {
    BackHandler(onBack = onBack)

    val prefs = uiState.preferences
    val isDarkResolved = when (prefs.themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val dynamicSupported = remember { supportsDynamicColor() }
    var showResetDialog by remember { mutableStateOf(false) }
    var activeGestureActionPickerSlot by remember { mutableStateOf<HomeGestureSlot?>(null) }
    var activeGestureAppPickerSlot by remember { mutableStateOf<HomeGestureSlot?>(null) }
    val appLabelsByComponent = remember(uiState.allApps) {
        uiState.allApps.associate { it.componentKey to it.label }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .testTag("settings_screen")
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .align(Alignment.TopCenter)
        ) {
            // Top Bar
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
                    testTag = "settings_back_button"
                )
                Text(
                    text = stringResource(R.string.settings_title),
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
                    .fillMaxWidth()
                    .testTag("settings_list"),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // 1. Default Launcher Integration Status
                item(key = "section_launcher") {
                    DotSectionHeader(title = stringResource(R.string.settings_section_launcher))
                }
                item(key = "default_launcher_card") {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (uiState.isDefaultLauncher) {
                                MaterialTheme.colorScheme.outline
                            } else {
                                MaterialTheme.colorScheme.secondary
                            }
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (uiState.isDefaultLauncher) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.secondary
                                            }
                                        )
                                )
                                Icon(
                                    imageVector = Icons.Outlined.Home,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = stringResource(
                                        if (uiState.isDefaultLauncher) {
                                            R.string.settings_default_home_active
                                        } else {
                                            R.string.settings_default_home_inactive
                                        }
                                    ),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }

                            if (!uiState.isDefaultLauncher) {
                                Button(
                                    onClick = onRequestDefaultLauncher,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.secondary,
                                        contentColor = MaterialTheme.colorScheme.onSecondary
                                    ),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .minimumInteractiveComponentSize()
                                        .testTag("settings_set_default_home_button")
                                ) {
                                    Text(
                                        text = stringResource(R.string.settings_default_home_button),
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                }
                            } else {
                                OutlinedButton(
                                    onClick = onOpenHomeSettings,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .minimumInteractiveComponentSize()
                                        .testTag("settings_manage_home_button")
                                ) {
                                    Text(
                                        text = stringResource(R.string.settings_default_home_manage),
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                }
                            }
                        }
                    }
                }

                // 2. Appearance & Icons
                item(key = "section_appearance") {
                    DotSectionHeader(title = stringResource(R.string.settings_section_appearance))
                }
                item(key = "theme_selector") {
                    DotSegmentedSelector(
                        title = stringResource(R.string.settings_theme_title),
                        options = listOf(
                            ThemeMode.DARK to stringResource(R.string.settings_theme_dark),
                            ThemeMode.LIGHT to stringResource(R.string.settings_theme_light),
                            ThemeMode.SYSTEM to stringResource(R.string.settings_theme_system)
                        ),
                        selected = prefs.themeMode,
                        onSelect = onSetThemeMode,
                        testTagPrefix = "settings_theme"
                    )
                }
                item(key = "accent_palette_selector") {
                    DotSegmentedSelector(
                        title = stringResource(R.string.settings_accent_title),
                        subtitle = if (dynamicSupported && prefs.useDynamicColor) {
                            stringResource(R.string.settings_accent_subtitle_dynamic)
                        } else {
                            null
                        },
                        options = listOf(
                            AccentPalette.NOTHING_RED to stringResource(R.string.settings_accent_red),
                            AccentPalette.ELECTRIC_BLUE to stringResource(R.string.settings_accent_blue),
                            AccentPalette.SOFT_AMBER to stringResource(R.string.settings_accent_amber)
                        ),
                        selected = prefs.accentPalette,
                        onSelect = onSetAccentPalette,
                        testTagPrefix = "settings_accent",
                        leadingIndicator = { palette, isSelected ->
                            val swatch = accentPreviewColor(palette, isDarkResolved)
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(swatch)
                                    .then(
                                        if (isSelected) {
                                            Modifier.border(
                                                1.5.dp,
                                                MaterialTheme.colorScheme.onPrimary,
                                                CircleShape
                                            )
                                        } else {
                                            Modifier
                                        }
                                    )
                            )
                        }
                    )
                }
                item(key = "dynamic_color_toggle") {
                    DotToggleRow(
                        title = stringResource(R.string.settings_dynamic_color_title),
                        subtitle = stringResource(
                            if (dynamicSupported) {
                                R.string.settings_dynamic_color_subtitle
                            } else {
                                R.string.settings_dynamic_color_unsupported
                            }
                        ),
                        checked = dynamicSupported && prefs.useDynamicColor,
                        onCheckedChange = onSetUseDynamicColor,
                        enabled = dynamicSupported,
                        testTag = "settings_dynamic_color_toggle"
                    )
                }
                item(key = "wallpaper_toggle") {
                    DotToggleRow(
                        title = stringResource(R.string.settings_wallpaper_title),
                        subtitle = stringResource(R.string.settings_wallpaper_subtitle),
                        checked = prefs.showSystemWallpaper,
                        onCheckedChange = onSetShowWallpaper,
                        testTag = "settings_wallpaper_toggle"
                    )
                }
                item(key = "wallpaper_picker") {
                    ActionSheetRow(
                        label = stringResource(R.string.settings_wallpaper_picker_button),
                        icon = Icons.Filled.Wallpaper,
                        testTag = "settings_wallpaper_picker_button",
                        onClick = onOpenWallpaperPicker
                    )
                }
                item(key = "icon_pack_row") {
                    Surface(
                        onClick = onOpenIconPackPicker,
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .testTag("settings_icon_pack_button")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Palette,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(20.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.settings_icon_pack_title),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = activeIconPackLabel
                                        ?: stringResource(R.string.settings_icon_pack_default),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                item(key = "mono_icons_toggle") {
                    DotToggleRow(
                        title = stringResource(R.string.settings_mono_icons_title),
                        subtitle = stringResource(R.string.settings_mono_icons_subtitle),
                        checked = prefs.monochromeIcons,
                        onCheckedChange = onSetMonochromeIcons,
                        testTag = "settings_mono_icons_toggle"
                    )
                }
                item(key = "icon_labels_toggle") {
                    DotToggleRow(
                        title = stringResource(R.string.settings_icon_labels_title),
                        subtitle = stringResource(R.string.settings_icon_labels_subtitle),
                        checked = prefs.showIconLabels,
                        onCheckedChange = onSetShowIconLabels,
                        testTag = "settings_icon_labels_toggle"
                    )
                }

                // 3. Layout & Grid
                item(key = "section_layout") {
                    DotSectionHeader(title = stringResource(R.string.settings_section_layout))
                }
                item(key = "icon_size_selector") {
                    DotSegmentedSelector(
                        title = stringResource(R.string.settings_icon_size_title),
                        options = listOf(
                            IconSizeOption.SMALL to stringResource(R.string.settings_icon_size_small),
                            IconSizeOption.MEDIUM to stringResource(R.string.settings_icon_size_medium),
                            IconSizeOption.LARGE to stringResource(R.string.settings_icon_size_large)
                        ),
                        selected = prefs.iconSize,
                        onSelect = onSetIconSize,
                        testTagPrefix = "settings_icon_size"
                    )
                }
                item(key = "home_columns_selector") {
                    DotSegmentedSelector(
                        title = stringResource(R.string.settings_home_columns_title),
                        options = LauncherUiState.SUPPORTED_COLUMNS.map { it to "$it" },
                        selected = prefs.homeColumns,
                        onSelect = onSetHomeColumns,
                        testTagPrefix = "settings_home_cols"
                    )
                }
                item(key = "dock_slots_selector") {
                    DotSegmentedSelector(
                        title = stringResource(R.string.settings_dock_slots_title),
                        subtitle = stringResource(R.string.settings_dock_slots_subtitle),
                        options = LauncherUiState.SUPPORTED_DOCK_SLOTS.map { it to "$it" },
                        selected = prefs.dockSlotCount,
                        onSelect = onSetDockSlotCount,
                        testTagPrefix = "settings_dock_slots"
                    )
                }
                if (dockOverflowCount > 0) {
                    item(key = "dock_overflow_manage_row") {
                        ActionSheetRow(
                            label = stringResource(
                                R.string.dock_overflow_settings_manage,
                                dockOverflowCount
                            ),
                            icon = Icons.Outlined.TouchApp,
                            accent = true,
                            testTag = "settings_manage_dock_overflow_button",
                            onClick = onOpenDockOverflow
                        )
                    }
                }
                item(key = "drawer_layout_selector") {
                    DotSegmentedSelector(
                        title = stringResource(R.string.settings_drawer_layout_title),
                        options = listOf(
                            DrawerLayoutMode.GRID to stringResource(R.string.settings_drawer_layout_grid),
                            DrawerLayoutMode.LIST to stringResource(R.string.settings_drawer_layout_list)
                        ),
                        selected = prefs.drawerLayout,
                        onSelect = onSetDrawerLayout,
                        testTagPrefix = "settings_drawer_layout"
                    )
                }
                if (prefs.drawerLayout == DrawerLayoutMode.GRID) {
                    item(key = "drawer_columns_selector") {
                        DotSegmentedSelector(
                            title = stringResource(R.string.settings_drawer_columns_title),
                            options = LauncherUiState.SUPPORTED_COLUMNS.map { it to "$it" },
                            selected = prefs.drawerColumns,
                            onSelect = onSetDrawerColumns,
                            testTagPrefix = "settings_drawer_cols"
                        )
                    }
                }

                // 4. Home Widgets
                item(key = "section_widgets") {
                    DotSectionHeader(title = stringResource(R.string.settings_section_widgets))
                }
                item(key = "clock_visible_toggle") {
                    DotToggleRow(
                        title = stringResource(R.string.settings_clock_visible_title),
                        subtitle = stringResource(R.string.settings_clock_visible_subtitle),
                        checked = prefs.showClock,
                        onCheckedChange = onSetShowClock,
                        testTag = "settings_clock_visible_toggle"
                    )
                }
                if (prefs.showClock) {
                    item(key = "clock_24h_toggle") {
                        DotToggleRow(
                            title = stringResource(R.string.settings_24h_clock_title),
                            subtitle = stringResource(R.string.settings_24h_clock_subtitle),
                            checked = prefs.use24HourClock,
                            onCheckedChange = onSetUse24HourClock,
                            testTag = "settings_24h_clock_toggle"
                        )
                    }
                }
                item(key = "date_visible_toggle") {
                    DotToggleRow(
                        title = stringResource(R.string.settings_date_visible_title),
                        subtitle = stringResource(R.string.settings_date_visible_subtitle),
                        checked = prefs.showDate,
                        onCheckedChange = onSetShowDate,
                        testTag = "settings_date_visible_toggle"
                    )
                }

                // 5. Gestures & Motion
                item(key = "section_gestures") {
                    DotSectionHeader(title = stringResource(R.string.settings_section_gestures))
                }
                item(key = "auto_focus_toggle") {
                    DotToggleRow(
                        title = stringResource(R.string.settings_auto_focus_title),
                        subtitle = stringResource(R.string.settings_auto_focus_subtitle),
                        checked = prefs.autoFocusSearch,
                        onCheckedChange = onSetAutoFocusSearch,
                        testTag = "settings_auto_focus_toggle"
                    )
                }
                item(key = "gesture_swipe_up_row") {
                    GestureSettingCard(
                        title = stringResource(R.string.settings_gesture_swipe_up_title),
                        action = prefs.swipeUpAction,
                        appLabel = prefs.swipeUpAppComponent?.let { appLabelsByComponent[it] },
                        helperNote = if (prefs.swipeUpAction == HomeGestureAction.OPEN_NOTIFICATIONS) {
                            stringResource(R.string.settings_swipe_down_note)
                        } else {
                            null
                        },
                        onClickAction = { activeGestureActionPickerSlot = HomeGestureSlot.SWIPE_UP },
                        onClickPickApp = { activeGestureAppPickerSlot = HomeGestureSlot.SWIPE_UP },
                        testTag = "settings_gesture_swipe_up",
                        appPickerTestTag = "settings_gesture_app_swipe_up"
                    )
                }
                item(key = "gesture_swipe_down_row") {
                    GestureSettingCard(
                        title = stringResource(R.string.settings_gesture_swipe_down_title),
                        action = prefs.swipeDownGestureAction,
                        appLabel = prefs.swipeDownAppComponent?.let { appLabelsByComponent[it] },
                        helperNote = stringResource(R.string.settings_swipe_down_note),
                        onClickAction = { activeGestureActionPickerSlot = HomeGestureSlot.SWIPE_DOWN },
                        onClickPickApp = { activeGestureAppPickerSlot = HomeGestureSlot.SWIPE_DOWN },
                        testTag = "settings_gesture_swipe_down",
                        appPickerTestTag = "settings_gesture_app_swipe_down"
                    )
                }
                item(key = "gesture_double_tap_row") {
                    GestureSettingCard(
                        title = stringResource(R.string.settings_gesture_double_tap_title),
                        action = prefs.doubleTapAction,
                        appLabel = prefs.doubleTapAppComponent?.let { appLabelsByComponent[it] },
                        helperNote = if (prefs.doubleTapAction == HomeGestureAction.OPEN_NOTIFICATIONS) {
                            stringResource(R.string.settings_swipe_down_note)
                        } else {
                            null
                        },
                        onClickAction = { activeGestureActionPickerSlot = HomeGestureSlot.DOUBLE_TAP },
                        onClickPickApp = { activeGestureAppPickerSlot = HomeGestureSlot.DOUBLE_TAP },
                        testTag = "settings_gesture_double_tap",
                        appPickerTestTag = "settings_gesture_app_double_tap"
                    )
                }
                item(key = "animation_selector") {
                    DotSegmentedSelector(
                        title = stringResource(R.string.settings_animations_title),
                        options = listOf(
                            AnimationLevel.STANDARD to stringResource(R.string.settings_anim_standard),
                            AnimationLevel.REDUCED to stringResource(R.string.settings_anim_reduced),
                            AnimationLevel.OFF to stringResource(R.string.settings_anim_off)
                        ),
                        selected = prefs.animationLevel,
                        onSelect = onSetAnimationLevel,
                        testTagPrefix = "settings_anim"
                    )
                }

                // 5b. Optional Notification Dots (hidden in default sideloadable builds)
                if (notificationDotsSupported) {
                    item(key = "section_notifications") {
                        DotSectionHeader(title = stringResource(R.string.settings_section_notifications))
                    }
                    item(key = "notification_dots_toggle") {
                        DotToggleRow(
                            title = stringResource(R.string.settings_notif_dots_title),
                            subtitle = stringResource(R.string.settings_notif_dots_subtitle),
                            checked = prefs.notificationDotsEnabled,
                            onCheckedChange = onSetNotificationDotsEnabled,
                            testTag = "settings_notif_dots_toggle"
                        )
                    }
                    item(key = "notification_access_card") {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_notif_access_card")
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = if (notificationAccessGranted) {
                                            Icons.Outlined.NotificationsActive
                                        } else {
                                            Icons.Outlined.NotificationsNone
                                        },
                                        contentDescription = null,
                                        tint = if (notificationAccessGranted) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.secondary
                                        },
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = stringResource(
                                            if (notificationAccessGranted) {
                                                R.string.settings_notif_access_granted
                                            } else {
                                                R.string.settings_notif_access_required
                                            }
                                        ),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                                Text(
                                    text = stringResource(R.string.settings_notif_privacy_note),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                ActionSheetRow(
                                    label = stringResource(R.string.settings_notif_access_button),
                                    icon = Icons.Outlined.NotificationsNone,
                                    accent = !notificationAccessGranted,
                                    testTag = "settings_notif_access_button",
                                    onClick = onOpenNotificationAccessSettings
                                )
                            }
                        }
                    }
                }

                // 5c. Local Backup & Restore (SAF)
                item(key = "section_backup") {
                    DotSectionHeader(title = stringResource(R.string.settings_section_backup))
                }
                item(key = "backup_export_row") {
                    Surface(
                        onClick = onExportBackup,
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .testTag("settings_backup_export_button")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Upload,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(20.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.settings_backup_export_title),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = stringResource(R.string.settings_backup_export_subtitle),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
                item(key = "backup_import_row") {
                    Surface(
                        onClick = onImportBackup,
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .testTag("settings_backup_import_button")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Download,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.settings_backup_import_title),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = stringResource(R.string.settings_backup_import_subtitle),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                // 6. Application Management
                item(key = "section_apps") {
                    DotSectionHeader(title = stringResource(R.string.settings_section_apps))
                }
                item(key = "hidden_apps_row") {
                    Surface(
                        onClick = onOpenHiddenApps,
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .testTag("settings_hidden_apps_button")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.VisibilityOff,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.settings_hidden_apps_title),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = stringResource(
                                        R.string.settings_hidden_apps_subtitle,
                                        prefs.hiddenPackages.size
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                item(key = "reset_settings_row") {
                    Surface(
                        onClick = { showResetDialog = true },
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(
                            1.dp,
                            MaterialTheme.colorScheme.secondary.copy(alpha = 0.5f)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .testTag("settings_reset_button")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.RestartAlt,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(20.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.settings_reset_title),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                                Text(
                                    text = stringResource(R.string.settings_reset_subtitle),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                // 7. On-Demand Architecture & Cache Telemetry
                item(key = "section_telemetry") {
                    DotSectionHeader(title = stringResource(R.string.settings_section_performance))
                }
                item(key = "telemetry_card") {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_telemetry_card")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.settings_telemetry_format,
                                    telemetry.installedAppCount,
                                    telemetry.cachedIconCount,
                                    formatBytesCompact(telemetry.iconCacheBytes),
                                    formatBytesCompact(telemetry.iconCacheBudgetBytes)
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = stringResource(
                                    R.string.settings_telemetry_detail,
                                    BuildConfig.VERSION_NAME
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                item(key = "bottom_spacer") {
                    Spacer(modifier = Modifier.height(16.dp))
                }
            }
        }
    }

    if (showResetDialog) {
        AlertDialog(
            onDismissRequest = { showResetDialog = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            title = {
                Text(
                    text = stringResource(R.string.settings_reset_confirm_title),
                    style = MaterialTheme.typography.titleLarge
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.settings_reset_confirm_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showResetDialog = false
                        onResetSettings()
                    },
                    modifier = Modifier.testTag("settings_reset_confirm_button")
                ) {
                    Text(
                        text = stringResource(R.string.settings_reset_confirm_action),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetDialog = false }) {
                    Text(
                        text = stringResource(R.string.settings_cancel_action),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        )
    }

    val editingSlot = activeGestureActionPickerSlot
    val appPickerSlot = activeGestureAppPickerSlot
    if (editingSlot != null || appPickerSlot != null) {
        Dialog(
            onDismissRequest = {
                activeGestureActionPickerSlot = null
                activeGestureAppPickerSlot = null
            }
        ) {
            if (editingSlot != null) {
                val slotTitle = when (editingSlot) {
                    HomeGestureSlot.SWIPE_UP -> stringResource(R.string.settings_gesture_swipe_up_title)
                    HomeGestureSlot.SWIPE_DOWN -> stringResource(R.string.settings_gesture_swipe_down_title)
                    HomeGestureSlot.DOUBLE_TAP -> stringResource(R.string.settings_gesture_double_tap_title)
                }
                val currentAction = when (editingSlot) {
                    HomeGestureSlot.SWIPE_UP -> prefs.swipeUpAction
                    HomeGestureSlot.SWIPE_DOWN -> prefs.swipeDownGestureAction
                    HomeGestureSlot.DOUBLE_TAP -> prefs.doubleTapAction
                }
                GestureActionPickerContent(
                    title = slotTitle,
                    selectedAction = currentAction,
                    onSelect = { selectedAction ->
                        onSetGestureAction(editingSlot, selectedAction)
                        activeGestureActionPickerSlot = null
                        if (selectedAction == HomeGestureAction.LAUNCH_APP) {
                            activeGestureAppPickerSlot = editingSlot
                        }
                    },
                    onDismiss = { activeGestureActionPickerSlot = null }
                )
            } else if (appPickerSlot != null) {
                val currentComponent = when (appPickerSlot) {
                    HomeGestureSlot.SWIPE_UP -> prefs.swipeUpAppComponent
                    HomeGestureSlot.SWIPE_DOWN -> prefs.swipeDownAppComponent
                    HomeGestureSlot.DOUBLE_TAP -> prefs.doubleTapAppComponent
                }
                GestureAppPickerContent(
                    apps = uiState.allApps,
                    selectedComponentKey = currentComponent,
                    onSelectApp = { app ->
                        onSetGestureAppComponent(appPickerSlot, app.componentKey)
                        activeGestureAppPickerSlot = null
                    },
                    onDismiss = { activeGestureAppPickerSlot = null }
                )
            }
        }
    }
}

@Composable
private fun GestureSettingCard(
    title: String,
    action: HomeGestureAction,
    appLabel: String?,
    onClickAction: () -> Unit,
    onClickPickApp: () -> Unit,
    testTag: String,
    appPickerTestTag: String,
    helperNote: String? = null
) {
    val actionSummary = if (action == HomeGestureAction.LAUNCH_APP && !appLabel.isNullOrBlank()) {
        stringResource(R.string.gesture_action_launch_app_named, appLabel)
    } else {
        gestureActionLabel(action)
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Surface(
                onClick = onClickAction,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .testTag(testTag)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.TouchApp,
                        contentDescription = null,
                        tint = if (action != HomeGestureAction.NONE) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(20.dp)
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = actionSummary,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (!helperNote.isNullOrBlank()) {
                            Text(
                                text = helperNote,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f)
                            )
                        }
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (action == HomeGestureAction.LAUNCH_APP) {
                OutlinedButton(
                    onClick = onClickPickApp,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp)
                        .padding(bottom = 12.dp)
                        .minimumInteractiveComponentSize()
                        .testTag(appPickerTestTag)
                ) {
                    Text(
                        text = if (!appLabel.isNullOrBlank()) {
                            stringResource(R.string.settings_gesture_change_app, appLabel)
                        } else {
                            stringResource(R.string.settings_gesture_no_app_selected)
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
            }
        }
    }
}

private fun formatBytesCompact(bytes: Long): String {
    if (bytes <= 0L) return "0 KB"
    val kb = bytes / 1024.0
    return if (kb < 1024.0) {
        String.format(Locale.US, "%.0f KB", kb)
    } else {
        String.format(Locale.US, "%.1f MB", kb / 1024.0)
    }
}
