package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.AppInfo
import com.example.model.DrawerLayoutMode
import com.example.model.LauncherUiState
import com.example.ui.components.DotAppIconBadge
import com.example.ui.components.DotIconButton
import com.example.ui.components.DotPatternDivider
import com.example.ui.components.DotSectionHeader
import com.example.ui.components.LauncherAppTile
import com.example.ui.components.toBadgeDp
import kotlinx.coroutines.launch

private sealed interface DrawerSectionEntry {
    val itemKey: String

    data class Header(val letter: Char) : DrawerSectionEntry {
        override val itemKey: String = "sec_hdr_$letter"
    }

    data class AppRow(val app: AppInfo) : DrawerSectionEntry {
        override val itemKey: String = app.componentKey
    }
}

@Composable
fun AppDrawerScreen(
    uiState: LauncherUiState,
    filteredApps: List<AppInfo>,
    autoFocusNow: Boolean,
    getCachedIcon: (String) -> ImageBitmap?,
    loadIcon: suspend (AppInfo) -> ImageBitmap?,
    onSearchQueryChange: (String) -> Unit,
    onSelectSectionLetter: (Char?) -> Unit,
    onToggleDrawerLayout: () -> Unit,
    onRetryDiscovery: () -> Unit,
    onAppTap: (AppInfo) -> Unit,
    onAppLongPress: (AppInfo) -> Unit,
    onOpenSettings: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    notificationDotCounts: Map<String, Int> = emptyMap(),
    favoriteApps: List<AppInfo> = emptyList()
) {
    BackHandler {
        if (uiState.searchQuery.isNotEmpty() || uiState.selectedSectionLetter != null) {
            onSearchQueryChange("")
            onSelectSectionLetter(null)
        } else {
            onBack()
        }
    }

    val prefs = uiState.preferences
    val gridState = rememberLazyGridState()
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    var activeScrubLetter by remember { mutableStateOf<Char?>(null) }

    val availableLetters by remember(filteredApps) {
        derivedStateOf {
            filteredApps.map { it.sectionLetter }.distinct()
        }
    }

    val showSectionHeaders = uiState.searchQuery.isBlank() &&
        uiState.selectedSectionLetter == null &&
        availableLetters.size > 1

    val drawerEntries: List<DrawerSectionEntry> by remember(filteredApps, showSectionHeaders) {
        derivedStateOf {
            if (!showSectionHeaders) {
                filteredApps.map<AppInfo, DrawerSectionEntry> { DrawerSectionEntry.AppRow(it) }
            } else {
                buildList<DrawerSectionEntry>(filteredApps.size + availableLetters.size) {
                    var lastLetter: Char? = null
                    filteredApps.forEach { app ->
                        if (app.sectionLetter != lastLetter) {
                            lastLetter = app.sectionLetter
                            add(DrawerSectionEntry.Header(app.sectionLetter))
                        }
                        add(DrawerSectionEntry.AppRow(app))
                    }
                }
            }
        }
    }

    val letterToIndex by remember(drawerEntries) {
        derivedStateOf {
            val map = LinkedHashMap<Char, Int>()
            drawerEntries.forEachIndexed { index, entry ->
                val letter = when (entry) {
                    is DrawerSectionEntry.Header -> entry.letter
                    is DrawerSectionEntry.AppRow -> entry.app.sectionLetter
                }
                if (letter !in map) {
                    map[letter] = index
                }
            }
            map
        }
    }

    LaunchedEffect(autoFocusNow, prefs.autoFocusSearch) {
        if (autoFocusNow || prefs.autoFocusSearch) {
            runCatching {
                focusRequester.requestFocus()
                keyboardController?.show()
            }
        }
    }

    val pinnedHomeSet = remember(prefs.homePinnedComponents) {
        prefs.homePinnedComponents.toSet()
    }
    val dockSet = remember(prefs.dockComponents) {
        prefs.dockComponents.toSet()
    }
    val favoriteSet = remember(prefs.favoriteDrawerComponents) {
        prefs.favoriteDrawerComponents.toSet()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .testTag("app_drawer_screen")
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp)
                .align(Alignment.TopCenter)
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            // Drawer Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DotIconButton(
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.drawer_back_cd),
                    onClick = onBack,
                    testTag = "drawer_back_button"
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.drawer_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = stringResource(R.string.drawer_count_format, filteredApps.size),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                DotIconButton(
                    icon = if (prefs.drawerLayout == DrawerLayoutMode.GRID) {
                        Icons.AutoMirrored.Outlined.ViewList
                    } else {
                        Icons.Outlined.GridView
                    },
                    contentDescription = stringResource(R.string.drawer_toggle_layout_cd),
                    onClick = onToggleDrawerLayout,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    testTag = "drawer_layout_toggle_button"
                )
                DotIconButton(
                    icon = Icons.Outlined.Settings,
                    contentDescription = stringResource(R.string.home_open_settings_cd),
                    onClick = onOpenSettings,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    testTag = "drawer_settings_button"
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Instant Search Field
            OutlinedTextField(
                value = uiState.searchQuery,
                onValueChange = onSearchQueryChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
                    .testTag("drawer_search_input"),
                singleLine = true,
                placeholder = {
                    Text(
                        text = stringResource(R.string.drawer_search_placeholder),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                },
                trailingIcon = {
                    if (uiState.searchQuery.isNotEmpty()) {
                        IconButton(
                            onClick = { onSearchQueryChange("") },
                            modifier = Modifier.testTag("drawer_clear_search_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = stringResource(R.string.drawer_clear_search_cd),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                },
                textStyle = MaterialTheme.typography.bodyLarge.copy(
                    color = MaterialTheme.colorScheme.onSurface
                ),
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MaterialTheme.colorScheme.secondary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    cursorColor = MaterialTheme.colorScheme.secondary
                ),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        keyboardController?.hide()
                        filteredApps.firstOrNull()?.let { onAppTap(it) }
                    }
                )
            )

            // Active Section Filter Pill
            if (uiState.selectedSectionLetter != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        onClick = { onSelectSectionLetter(null) },
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "${stringResource(R.string.drawer_filter_prefix)} ${uiState.selectedSectionLetter}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = stringResource(R.string.drawer_clear_filter_cd),
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            }

            // Inline Retry Strip when a background refresh failed but cached apps remain usable
            if (uiState.appDiscoveryError != null && uiState.allApps.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("drawer_refresh_error_banner")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = stringResource(R.string.drawer_error_refresh_banner),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        TextButton(
                            onClick = onRetryDiscovery,
                            modifier = Modifier.testTag("drawer_inline_retry_button")
                        ) {
                            Text(
                                text = stringResource(R.string.drawer_retry),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.secondary
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            DotPatternDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // User-managed Favorites strip (zero usage tracking, zero network)
            if (favoriteApps.isNotEmpty() &&
                uiState.searchQuery.isBlank() &&
                uiState.selectedSectionLetter == null
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .testTag("drawer_favorites_section"),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    DotSectionHeader(title = stringResource(R.string.drawer_favorites_header))
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(vertical = 2.dp)
                    ) {
                        items(favoriteApps, key = { "fav_${it.componentKey}" }) { favApp ->
                            LauncherAppTile(
                                app = favApp,
                                getCachedIcon = getCachedIcon,
                                loadIcon = loadIcon,
                                monochromeIcons = prefs.monochromeIcons,
                                iconSize = 46.dp,
                                showLabel = prefs.showIconLabels,
                                onTap = { onAppTap(favApp) },
                                onLongPress = { onAppLongPress(favApp) },
                                testTagPrefix = "drawer_fav",
                                iconPackKey = prefs.selectedIconPackPackage,
                                hasNotificationDot = (notificationDotCounts[favApp.packageName] ?: 0) > 0,
                                modifier = Modifier.width(72.dp)
                            )
                        }
                    }
                    DotPatternDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Main Drawer Body + Right-Edge Unicode Alphabet Fast Scroller
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                when {
                    uiState.isLoadingApps && uiState.allApps.isEmpty() -> {
                        Column(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .testTag("drawer_loading_state"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(
                                color = MaterialTheme.colorScheme.secondary,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(28.dp)
                            )
                            Text(
                                text = stringResource(R.string.drawer_loading),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    uiState.appDiscoveryError != null && uiState.allApps.isEmpty() -> {
                        DrawerErrorState(
                            errorDetail = uiState.appDiscoveryError,
                            onRetry = onRetryDiscovery,
                            modifier = Modifier.align(Alignment.Center)
                        )
                    }

                    filteredApps.isEmpty() -> {
                        Column(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(24.dp)
                                .testTag("drawer_empty_state"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            val trimmedQuery = uiState.searchQuery.trim()
                            Text(
                                text = when {
                                    trimmedQuery.isNotEmpty() ->
                                        stringResource(R.string.drawer_empty_search_query, trimmedQuery)
                                    uiState.selectedSectionLetter != null ->
                                        stringResource(R.string.drawer_empty_search)
                                    else ->
                                        stringResource(R.string.drawer_empty_apps)
                                },
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                            if (uiState.searchQuery.isNotBlank() || uiState.selectedSectionLetter != null) {
                                OutlinedButton(
                                    onClick = {
                                        onSearchQueryChange("")
                                        onSelectSectionLetter(null)
                                    },
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("drawer_reset_filters_button")
                                ) {
                                    Text(
                                        text = stringResource(R.string.drawer_reset_filters),
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                }
                            }
                        }
                    }

                    else -> {
                        val showFastRail = availableLetters.size > 1 && uiState.searchQuery.isBlank()
                        Row(modifier = Modifier.fillMaxSize()) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                            ) {
                                if (prefs.drawerLayout == DrawerLayoutMode.GRID) {
                                    LazyVerticalGrid(
                                        columns = GridCells.Fixed(prefs.drawerColumns),
                                        state = gridState,
                                        contentPadding = PaddingValues(top = 8.dp, bottom = 28.dp),
                                        verticalArrangement = Arrangement.spacedBy(12.dp),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .testTag("drawer_apps_grid")
                                    ) {
                                        items(
                                            items = drawerEntries,
                                            key = { it.itemKey },
                                            span = { entry ->
                                                when (entry) {
                                                    is DrawerSectionEntry.Header -> GridItemSpan(maxLineSpan)
                                                    is DrawerSectionEntry.AppRow -> GridItemSpan(1)
                                                }
                                            }
                                        ) { entry ->
                                            when (entry) {
                                                is DrawerSectionEntry.Header -> {
                                                    DrawerAlphabetHeader(letter = entry.letter)
                                                }
                                                is DrawerSectionEntry.AppRow -> {
                                                    val app = entry.app
                                                    LauncherAppTile(
                                                        app = app,
                                                        getCachedIcon = getCachedIcon,
                                                        loadIcon = loadIcon,
                                                        monochromeIcons = prefs.monochromeIcons,
                                                        iconSize = prefs.iconSize.toBadgeDp(),
                                                        showLabel = prefs.showIconLabels,
                                                        onTap = { onAppTap(app) },
                                                        onLongPress = { onAppLongPress(app) },
                                                        testTagPrefix = "drawer_app",
                                                        iconPackKey = prefs.selectedIconPackPackage,
                                                        hasNotificationDot = (notificationDotCounts[app.packageName] ?: 0) > 0
                                                    )
                                                }
                                            }
                                        }
                                    }
                                } else {
                                    LazyColumn(
                                        state = listState,
                                        contentPadding = PaddingValues(top = 6.dp, bottom = 28.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .testTag("drawer_apps_list")
                                    ) {
                                        items(
                                            items = drawerEntries,
                                            key = { it.itemKey }
                                        ) { entry ->
                                            when (entry) {
                                                is DrawerSectionEntry.Header -> {
                                                    DrawerAlphabetHeader(letter = entry.letter)
                                                }
                                                is DrawerSectionEntry.AppRow -> {
                                                    val app = entry.app
                                                    DrawerAppListRow(
                                                        app = app,
                                                        isPinnedHome = app.componentKey in pinnedHomeSet,
                                                        isInDock = app.componentKey in dockSet,
                                                        isFavorite = app.componentKey in favoriteSet,
                                                        monochromeIcons = prefs.monochromeIcons,
                                                        iconPackKey = prefs.selectedIconPackPackage,
                                                        hasNotificationDot = (notificationDotCounts[app.packageName] ?: 0) > 0,
                                                        getCachedIcon = getCachedIcon,
                                                        loadIcon = loadIcon,
                                                        onTap = { onAppTap(app) },
                                                        onLongPress = { onAppLongPress(app) }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            if (showFastRail) {
                                FastAlphabetScroller(
                                    letters = availableLetters,
                                    activeLetter = activeScrubLetter,
                                    onLetterSelected = { letter ->
                                        activeScrubLetter = letter
                                        val targetIdx = letterToIndex[letter] ?: return@FastAlphabetScroller
                                        coroutineScope.launch {
                                            if (prefs.drawerLayout == DrawerLayoutMode.GRID) {
                                                gridState.scrollToItem(targetIdx)
                                            } else {
                                                listState.scrollToItem(targetIdx)
                                            }
                                        }
                                    },
                                    onScrubEnded = {
                                        activeScrubLetter = null
                                    }
                                )
                            }
                        }
                    }
                }

                // Floating Dot-Matrix Letter Indicator during Fast Scroll
                activeScrubLetter?.let { letter ->
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.secondary,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(72.dp)
                            .testTag("drawer_fast_scroll_indicator")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = letter.toString(),
                                style = MaterialTheme.typography.headlineMedium,
                                color = MaterialTheme.colorScheme.onSecondary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DrawerErrorState(
    errorDetail: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.55f)),
        modifier = modifier
            .padding(24.dp)
            .widthIn(max = 360.dp)
            .testTag("drawer_error_state")
    ) {
        Column(
            modifier = Modifier.padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.size(30.dp)
            )
            Text(
                text = stringResource(R.string.drawer_error_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center
            )
            Text(
                text = stringResource(R.string.drawer_error_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            if (errorDetail.isNotBlank()) {
                Text(
                    text = errorDetail,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Button(
                onClick = onRetry,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.secondary,
                    contentColor = MaterialTheme.colorScheme.onSecondary
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("drawer_retry_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.drawer_retry),
                    style = MaterialTheme.typography.labelLarge
                )
            }
        }
    }
}

@Composable
private fun DrawerAlphabetHeader(letter: Char) {
    val sectionCd = stringResource(R.string.drawer_section_header_cd, letter.toString())
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 2.dp)
            .semantics {
                heading()
                contentDescription = sectionCd
            }
            .testTag("drawer_section_header_$letter"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.secondary)
        )
        Text(
            text = letter.toString(),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
        DotPatternDivider(
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.outlineVariant
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DrawerAppListRow(
    app: AppInfo,
    isPinnedHome: Boolean,
    isInDock: Boolean,
    isFavorite: Boolean,
    monochromeIcons: Boolean,
    iconPackKey: String?,
    hasNotificationDot: Boolean,
    getCachedIcon: (String) -> ImageBitmap?,
    loadIcon: suspend (AppInfo) -> ImageBitmap?,
    onTap: () -> Unit,
    onLongPress: () -> Unit
) {
    val haptics = LocalHapticFeedback.current
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .combinedClickable(
                onClick = onTap,
                onLongClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongPress()
                }
            )
            .minimumInteractiveComponentSize()
            .testTag("drawer_app_${app.packageName}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            DotAppIconBadge(
                app = app,
                getCachedIcon = getCachedIcon,
                loadIcon = loadIcon,
                monochrome = monochromeIcons,
                size = 44.dp,
                iconPackKey = iconPackKey,
                hasNotificationDot = hasNotificationDot
            )
            Text(
                text = app.label,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (isFavorite) {
                DrawerBadgePill(text = stringResource(R.string.drawer_favorite_badge), accent = true)
            }
            if (isPinnedHome) {
                DrawerBadgePill(text = stringResource(R.string.drawer_pinned_badge))
            }
            if (isInDock) {
                DrawerBadgePill(text = stringResource(R.string.drawer_dock_badge), accent = true)
            }
        }
    }
}

@Composable
private fun DrawerBadgePill(text: String, accent: Boolean = false) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = if (accent) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .border(
                width = 1.dp,
                color = if (accent) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outline,
                shape = RoundedCornerShape(6.dp)
            )
            .padding(horizontal = 6.dp, vertical = 2.dp)
    )
}

@Composable
private fun FastAlphabetScroller(
    letters: List<Char>,
    activeLetter: Char?,
    onLetterSelected: (Char) -> Unit,
    onScrubEnded: () -> Unit
) {
    val haptics = LocalHapticFeedback.current
    var railHeightPx by remember { mutableIntStateOf(1) }
    var lastEmitted by remember { mutableStateOf<Char?>(null) }
    val cd = stringResource(R.string.drawer_fast_scroll_cd)

    // Keep rail visually crisp even when mixing multiple Unicode scripts (e.g. Latin + Persian/Arabic)
    val displayedLetters = remember(letters) {
        if (letters.size <= MAX_RAIL_LABELS) {
            letters
        } else {
            val step = (letters.size - 1).toFloat() / (MAX_RAIL_LABELS - 1).toFloat()
            List(MAX_RAIL_LABELS) { i ->
                letters[(i * step).toInt().coerceIn(0, letters.lastIndex)]
            }.distinct()
        }
    }

    fun resolveLetterAt(y: Float): Char? {
        if (letters.isEmpty() || railHeightPx <= 0) return null
        val fraction = (y / railHeightPx.toFloat()).coerceIn(0f, 0.9999f)
        val idx = (fraction * letters.size).toInt().coerceIn(0, letters.lastIndex)
        return letters[idx]
    }

    Column(
        modifier = Modifier
            .fillMaxHeight()
            .width(28.dp)
            .padding(vertical = 8.dp)
            .onSizeChanged { railHeightPx = it.height.coerceAtLeast(1) }
            .pointerInput(letters) {
                detectTapGestures { offset ->
                    val letter = resolveLetterAt(offset.y) ?: return@detectTapGestures
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onLetterSelected(letter)
                    onScrubEnded()
                }
            }
            .pointerInput(letters) {
                detectVerticalDragGestures(
                    onDragStart = { offset ->
                        val letter = resolveLetterAt(offset.y) ?: return@detectVerticalDragGestures
                        lastEmitted = letter
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onLetterSelected(letter)
                    },
                    onDragEnd = {
                        lastEmitted = null
                        onScrubEnded()
                    },
                    onDragCancel = {
                        lastEmitted = null
                        onScrubEnded()
                    },
                    onVerticalDrag = { change, _ ->
                        change.consume()
                        val letter = resolveLetterAt(change.position.y) ?: return@detectVerticalDragGestures
                        if (letter != lastEmitted) {
                            lastEmitted = letter
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onLetterSelected(letter)
                        }
                    }
                )
            }
            .semantics { contentDescription = cd }
            .testTag("drawer_fast_scroller"),
        verticalArrangement = Arrangement.SpaceEvenly,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        displayedLetters.forEach { letter ->
            val isActive = letter == activeLetter
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(
                        if (isActive) MaterialTheme.colorScheme.secondary else Color.Transparent
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = letter.toString(),
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    softWrap = false,
                    color = if (isActive) {
                        MaterialTheme.colorScheme.onSecondary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
        }
    }
}

private const val MAX_RAIL_LABELS = 28
