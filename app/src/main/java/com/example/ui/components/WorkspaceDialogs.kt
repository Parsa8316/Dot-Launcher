package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.example.R
import com.example.data.iconpack.IconPackInfo
import com.example.data.workspace.HomePageModel
import com.example.data.workspace.WorkspaceItemModel
import com.example.model.AppInfo
import com.example.model.HomeGestureAction

/**
 * Interactive Folder dialog: launch member apps, rename folder, add apps, reorder apps,
 * move an app out to a Home page, release apps, or delete the folder.
 */
@Composable
fun FolderOverlayDialog(
    folder: WorkspaceItemModel.FolderItem,
    memberApps: List<AppInfo>,
    addableApps: List<AppInfo>,
    pages: List<HomePageModel>,
    iconSizeDp: Dp,
    monochromeIcons: Boolean,
    showLabels: Boolean,
    iconPackKey: String?,
    notificationDotCounts: Map<String, Int>,
    getCachedIcon: (String) -> ImageBitmap?,
    loadIcon: suspend (AppInfo) -> ImageBitmap?,
    onDismiss: () -> Unit,
    onAppTap: (AppInfo) -> Unit,
    onRenameFolder: (String) -> Unit,
    onAddAppToFolder: (AppInfo) -> Unit,
    onRemoveAppFromFolder: (String) -> Unit,
    onMoveAppToPage: (String, Long) -> Unit,
    onReorderFolderApp: (Int, Int) -> Unit,
    onDeleteFolder: (Boolean) -> Unit,
    errorMessage: String? = null
) {
    BackHandler(onBack = onDismiss)

    var isManaging by remember(folder.id) { mutableStateOf(false) }
    var isRenaming by remember(folder.id) { mutableStateOf(false) }
    var showAddApps by remember(folder.id) { mutableStateOf(false) }
    var draftName by remember(folder.id, folder.name) { mutableStateOf(folder.name) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("folder_dialog_${folder.id}"),
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (isRenaming) {
                        OutlinedTextField(
                            value = draftName,
                            onValueChange = { draftName = it.take(32) },
                            singleLine = true,
                            label = { Text(stringResource(R.string.folder_name_label)) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("folder_rename_input")
                        )
                        IconButton(
                            onClick = {
                                onRenameFolder(draftName)
                                isRenaming = false
                            },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("folder_rename_confirm")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = stringResource(R.string.folder_rename_save),
                                tint = MaterialTheme.colorScheme.secondary
                            )
                        }
                    } else {
                        Text(
                            text = folder.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("folder_dialog_title")
                        )
                        IconButton(
                            onClick = { isRenaming = true },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("folder_rename_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Edit,
                                contentDescription = stringResource(R.string.folder_rename_cd),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(
                            onClick = { isManaging = !isManaging },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("folder_manage_toggle")
                        ) {
                            Icon(
                                imageVector = if (isManaging) Icons.Filled.Check else Icons.Filled.Add,
                                contentDescription = stringResource(R.string.folder_manage_cd),
                                tint = if (isManaging) {
                                    MaterialTheme.colorScheme.secondary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("folder_close_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = stringResource(R.string.folder_close_cd),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                DotPatternDivider(color = MaterialTheme.colorScheme.outlineVariant)

                if (showAddApps) {
                    Text(
                        text = stringResource(R.string.folder_add_app_title),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (addableApps.isEmpty()) {
                        Text(
                            text = stringResource(R.string.folder_no_addable_apps),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 260.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            items(addableApps, key = { it.componentKey }) { app ->
                                Surface(
                                    onClick = {
                                        onAddAppToFolder(app)
                                        showAddApps = false
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("folder_add_candidate_${app.packageName}")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        DotAppIconBadge(
                                            app = app,
                                            getCachedIcon = getCachedIcon,
                                            loadIcon = loadIcon,
                                            monochrome = monochromeIcons,
                                            size = 36.dp,
                                            iconPackKey = iconPackKey
                                        )
                                        Text(
                                            text = app.label,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Icon(
                                            imageVector = Icons.Filled.Add,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.secondary
                                        )
                                    }
                                }
                            }
                        }
                    }
                    OutlinedButton(
                        onClick = { showAddApps = false },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.action_cancel))
                    }
                } else {
                    if (memberApps.isEmpty()) {
                        Text(
                            text = stringResource(R.string.folder_empty_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 12.dp)
                        )
                    } else if (!isManaging) {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(3),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 300.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            itemsIndexed(
                                items = memberApps,
                                key = { _, app -> app.componentKey }
                            ) { _, app ->
                                LauncherAppTile(
                                    app = app,
                                    getCachedIcon = getCachedIcon,
                                    loadIcon = loadIcon,
                                    monochromeIcons = monochromeIcons,
                                    iconSize = iconSizeDp,
                                    showLabel = showLabels,
                                    onTap = { onAppTap(app) },
                                    onLongPress = { isManaging = true },
                                    testTagPrefix = "folder_app",
                                    iconPackKey = iconPackKey,
                                    hasNotificationDot = (notificationDotCounts[app.packageName] ?: 0) > 0
                                )
                            }
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 260.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            itemsIndexed(
                                items = memberApps,
                                key = { _, app -> app.componentKey }
                            ) { index, app ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        DotAppIconBadge(
                                            app = app,
                                            getCachedIcon = getCachedIcon,
                                            loadIcon = loadIcon,
                                            monochrome = monochromeIcons,
                                            size = 34.dp,
                                            iconPackKey = iconPackKey
                                        )
                                        Text(
                                            text = app.label,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        if (index > 0) {
                                            IconButton(
                                                onClick = { onReorderFolderApp(index, index - 1) },
                                                modifier = Modifier
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("folder_app_up_${app.packageName}")
                                            ) {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                                    contentDescription = stringResource(R.string.action_move_earlier)
                                                )
                                            }
                                        }
                                        if (index < memberApps.lastIndex) {
                                            IconButton(
                                                onClick = { onReorderFolderApp(index, index + 1) },
                                                modifier = Modifier
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("folder_app_down_${app.packageName}")
                                            ) {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                                    contentDescription = stringResource(R.string.action_move_later)
                                                )
                                            }
                                        }
                                        val targetPageId = folder.pageId
                                        if (pages.any { it.id == targetPageId }) {
                                            IconButton(
                                                onClick = { onMoveAppToPage(app.componentKey, targetPageId) },
                                                modifier = Modifier
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("folder_app_move_out_${app.packageName}")
                                            ) {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Outlined.DriveFileMove,
                                                    contentDescription = stringResource(R.string.folder_move_app_to_home)
                                                )
                                            }
                                        }
                                        IconButton(
                                            onClick = { onRemoveAppFromFolder(app.componentKey) },
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .testTag("folder_app_remove_${app.packageName}")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.Close,
                                                contentDescription = stringResource(R.string.folder_remove_app_cd),
                                                tint = MaterialTheme.colorScheme.secondary
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (!errorMessage.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("folder_error_banner")
                        ) {
                            Text(
                                text = errorMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { showAddApps = true },
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .minimumInteractiveComponentSize()
                                .testTag("folder_add_app_button")
                        ) {
                            Text(
                                text = stringResource(R.string.folder_add_app_button),
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        OutlinedButton(
                            onClick = { onDeleteFolder(true) },
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary),
                            modifier = Modifier
                                .weight(1f)
                                .minimumInteractiveComponentSize()
                                .testTag("folder_delete_button")
                        ) {
                            Text(
                                text = stringResource(R.string.folder_delete),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.secondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Bottom sheet to create, rename, reorder, select, and delete Home Screen pages.
 * Explicitly prevents deleting the last remaining Home page.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun PageManagerSheet(
    pages: List<HomePageModel>,
    activePageId: Long,
    onDismiss: () -> Unit,
    onSelectPage: (Long) -> Unit,
    onCreatePage: (String) -> Unit,
    onRenamePage: (Long, String) -> Unit,
    onDeletePage: (Long) -> Unit,
    onMovePageByDelta: (Long, Int) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var renamingPageId by remember { mutableStateOf<Long?>(null) }
    var renameDraft by remember { mutableStateOf("") }
    var newPageName by remember { mutableStateOf("") }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(vertical = 12.dp)
                    .width(40.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.outline)
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .semantics { testTagsAsResourceId = true }
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .testTag("page_manager_sheet"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            DotSectionHeader(title = stringResource(R.string.pages_manager_title))

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 300.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                itemsIndexed(pages, key = { _, p -> p.id }) { index, page ->
                    val isActive = page.id == activePageId
                    val canDelete = pages.size > 1
                    Surface(
                        onClick = {
                            onSelectPage(page.id)
                            onDismiss()
                        },
                        shape = RoundedCornerShape(14.dp),
                        color = if (isActive) {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        } else {
                            MaterialTheme.colorScheme.surfaceContainer
                        },
                        border = BorderStroke(
                            1.dp,
                            if (isActive) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outline
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("page_manager_row_${page.id}")
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            if (renamingPageId == page.id) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedTextField(
                                        value = renameDraft,
                                        onValueChange = { renameDraft = it.take(32) },
                                        singleLine = true,
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("page_rename_input_${page.id}")
                                    )
                                    IconButton(
                                        onClick = {
                                            onRenamePage(page.id, renameDraft)
                                            renamingPageId = null
                                        },
                                        modifier = Modifier.testTag("page_rename_confirm_${page.id}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Check,
                                            contentDescription = stringResource(R.string.folder_rename_save),
                                            tint = MaterialTheme.colorScheme.secondary
                                        )
                                    }
                                }
                            } else {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = page.title,
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = stringResource(R.string.pages_item_count, page.items.size),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    if (index > 0) {
                                        IconButton(
                                            onClick = { onMovePageByDelta(page.id, -1) },
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .testTag("page_move_up_${page.id}")
                                        ) {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                                contentDescription = stringResource(R.string.action_move_earlier)
                                            )
                                        }
                                    }
                                    if (index < pages.lastIndex) {
                                        IconButton(
                                            onClick = { onMovePageByDelta(page.id, 1) },
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .testTag("page_move_down_${page.id}")
                                        ) {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                                contentDescription = stringResource(R.string.action_move_later)
                                            )
                                        }
                                    }
                                    IconButton(
                                        onClick = {
                                            renamingPageId = page.id
                                            renameDraft = page.title
                                        },
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("page_rename_btn_${page.id}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Edit,
                                            contentDescription = stringResource(R.string.pages_rename_cd)
                                        )
                                    }
                                    IconButton(
                                        onClick = { onDeletePage(page.id) },
                                        enabled = canDelete,
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("page_delete_btn_${page.id}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Delete,
                                            contentDescription = stringResource(R.string.pages_delete_cd),
                                            tint = if (canDelete) {
                                                MaterialTheme.colorScheme.secondary
                                            } else {
                                                MaterialTheme.colorScheme.outline
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            val defaultNewPageTitle = stringResource(R.string.pages_new_placeholder, pages.size + 1)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = newPageName,
                    onValueChange = { newPageName = it.take(32) },
                    singleLine = true,
                    placeholder = {
                        Text(defaultNewPageTitle)
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("page_create_input")
                )
                Button(
                    onClick = {
                        val title = newPageName.trim()
                            .ifEmpty { defaultNewPageTitle }
                        onCreatePage(title)
                        newPageName = ""
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("page_create_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.pages_add_button))
                }
            }
        }
    }
}

/**
 * Dialog for selecting either System Default (original icons) or an installed standard
 * Android icon pack discovered via Nova/ADW theme conventions.
 */
@Composable
fun IconPackPickerDialog(
    installedPacks: List<IconPackInfo>,
    selectedPackage: String?,
    onSelect: (String?) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Palette,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.secondary
                )
                Text(
                    text = stringResource(R.string.settings_icon_pack_dialog_title),
                    style = MaterialTheme.typography.titleMedium
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("icon_pack_dialog"),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IconPackOptionRow(
                    title = stringResource(R.string.settings_icon_pack_default),
                    subtitle = stringResource(R.string.settings_icon_pack_default_desc),
                    selected = selectedPackage == null,
                    onClick = { onSelect(null) },
                    testTag = "icon_pack_option_default"
                )
                if (installedPacks.isEmpty()) {
                    Text(
                        text = stringResource(R.string.settings_icon_pack_none_installed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(top = 4.dp)
                    ) {
                        items(installedPacks, key = { it.packageName }) { pack ->
                            IconPackOptionRow(
                                title = pack.label,
                                subtitle = pack.packageName,
                                selected = selectedPackage == pack.packageName,
                                onClick = { onSelect(pack.packageName) },
                                testTag = "icon_pack_option_${pack.packageName}"
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("icon_pack_dialog_close")
            ) {
                Text(stringResource(R.string.action_close))
            }
        }
    )
}

@Composable
private fun IconPackOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.surfaceContainerHigh
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
        border = BorderStroke(
            1.dp,
            if (selected) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (selected) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.secondary
                )
            }
        }
    }
}

/**
 * Dialog for picking a [HomeGestureAction] for Swipe Up, Swipe Down, or Double Tap on Home.
 */
@Composable
fun GestureActionPickerDialog(
    title: String,
    selectedAction: HomeGestureAction,
    onSelect: (HomeGestureAction) -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        GestureActionPickerContent(
            title = title,
            selectedAction = selectedAction,
            onSelect = onSelect,
            onDismiss = onDismiss
        )
    }
}

@Composable
fun GestureActionPickerContent(
    title: String,
    selectedAction: HomeGestureAction,
    onSelect: (HomeGestureAction) -> Unit,
    onDismiss: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.TouchApp,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.secondary
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("gesture_action_dialog_close")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.action_close),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .testTag("gesture_action_picker_dialog"),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(HomeGestureAction.entries, key = { it.name }) { action ->
                    val isSelected = action == selectedAction
                    Surface(
                        onClick = { onSelect(action) },
                        shape = RoundedCornerShape(12.dp),
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        } else {
                            MaterialTheme.colorScheme.surfaceContainer
                        },
                        border = BorderStroke(
                            1.dp,
                            if (isSelected) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outlineVariant
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .semantics { selected = isSelected }
                            .testTag("gesture_option_${action.name.lowercase()}")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = gestureActionLabel(action),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (action == HomeGestureAction.OPEN_NOTIFICATIONS) {
                                    Text(
                                        text = stringResource(R.string.gesture_action_open_notifications_note),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.secondary
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Searchable dialog for choosing a target launchable app for [HomeGestureAction.LAUNCH_APP].
 */
@Composable
fun GestureAppPickerDialog(
    apps: List<AppInfo>,
    selectedComponentKey: String?,
    onSelectApp: (AppInfo) -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        GestureAppPickerContent(
            apps = apps,
            selectedComponentKey = selectedComponentKey,
            onSelectApp = onSelectApp,
            onDismiss = onDismiss
        )
    }
}

@Composable
fun GestureAppPickerContent(
    apps: List<AppInfo>,
    selectedComponentKey: String?,
    onSelectApp: (AppInfo) -> Unit,
    onDismiss: () -> Unit
) {
    var isSearching by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    val filteredApps = remember(apps, searchQuery) {
        val trimmed = searchQuery.trim().lowercase()
        if (trimmed.isEmpty()) {
            apps
        } else {
            apps.filter {
                it.normalizedLabel.contains(trimmed) || it.normalizedPackageName.contains(trimmed)
            }
        }
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("gesture_app_picker_dialog")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = stringResource(R.string.settings_gesture_app_picker_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = {
                        isSearching = !isSearching
                        if (!isSearching) searchQuery = ""
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("gesture_app_picker_search_toggle")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = stringResource(R.string.settings_gesture_app_search_hint),
                        tint = if (isSearching) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("gesture_app_dialog_close")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.action_close),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (isSearching) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                        Box(modifier = Modifier.weight(1f)) {
                            if (searchQuery.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.settings_gesture_app_search_hint),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            BasicTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it.take(48) },
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyMedium.copy(
                                    color = MaterialTheme.colorScheme.onSurface
                                ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.secondary),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("gesture_app_picker_search")
                            )
                        }
                    }
                }
            }
            if (filteredApps.isEmpty()) {
                Text(
                    text = stringResource(R.string.settings_gesture_no_apps_available),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 300.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(filteredApps, key = { it.componentKey }) { app ->
                        val isSelected = app.componentKey == selectedComponentKey
                        Surface(
                            onClick = { onSelectApp(app) },
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            } else {
                                MaterialTheme.colorScheme.surfaceContainer
                            },
                            border = BorderStroke(
                                1.dp,
                                if (isSelected) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outlineVariant
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                                .semantics { selected = isSelected }
                                .testTag("gesture_app_option_${app.packageName}")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = app.label,
                                        style = MaterialTheme.typography.labelLarge,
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
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Filled.Check,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.secondary
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun gestureActionLabel(action: HomeGestureAction): String = when (action) {
    HomeGestureAction.NONE -> stringResource(R.string.gesture_action_none)
    HomeGestureAction.OPEN_APP_DRAWER -> stringResource(R.string.gesture_action_open_drawer)
    HomeGestureAction.QUICK_SEARCH -> stringResource(R.string.gesture_action_quick_search)
    HomeGestureAction.OPEN_NOTIFICATIONS -> stringResource(R.string.gesture_action_open_notifications)
    HomeGestureAction.RETURN_HOME -> stringResource(R.string.gesture_action_return_home)
    HomeGestureAction.OPEN_SETTINGS -> stringResource(R.string.gesture_action_open_settings)
    HomeGestureAction.OPEN_CUSTOMIZE -> stringResource(R.string.gesture_action_open_customize)
    HomeGestureAction.OPEN_PAGE_MANAGER -> stringResource(R.string.gesture_action_open_page_manager)
    HomeGestureAction.LAUNCH_APP -> stringResource(R.string.gesture_action_launch_app)
}

/**
 * Accessible dialog for viewing and managing all pinned Dock apps (visible + overflow)
 * when the configured Dock slot count is lower than the number of pinned Dock apps.
 *
 * Allows launching, reordering (promoting overflow apps into visible slots), moving safely
 * back to the Home screen, or explicitly removing from the Dock without silent data loss.
 */
@Composable
fun DockOverflowDialog(
    dockApps: List<AppInfo>,
    visibleSlotCount: Int,
    getCachedIcon: (String) -> ImageBitmap?,
    loadIcon: suspend (AppInfo) -> ImageBitmap?,
    monochromeIcons: Boolean,
    iconPackKey: String?,
    onLaunchApp: (AppInfo) -> Unit,
    onMoveByDelta: (String, Int) -> Unit,
    onMoveToHome: (AppInfo) -> Unit,
    onRemoveFromDock: (AppInfo) -> Unit,
    onDismiss: () -> Unit
) {
    val visibleCount = dockApps.size.coerceAtMost(visibleSlotCount)
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("dock_overflow_dialog")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.dock_overflow_dialog_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("dock_overflow_dialog_close")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.action_close),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Text(
                    text = stringResource(
                        R.string.dock_overflow_dialog_subtitle,
                        visibleCount,
                        dockApps.size
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .testTag("dock_overflow_list"),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(dockApps, key = { _, app -> app.componentKey }) { index, app ->
                        val isOverflow = index >= visibleSlotCount
                        Surface(
                            onClick = {
                                onDismiss()
                                onLaunchApp(app)
                            },
                            shape = RoundedCornerShape(14.dp),
                            color = if (isOverflow) {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            } else {
                                MaterialTheme.colorScheme.surfaceContainer
                            },
                            border = BorderStroke(
                                1.dp,
                                if (isOverflow) {
                                    MaterialTheme.colorScheme.secondary.copy(alpha = 0.65f)
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant
                                }
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("dock_overflow_row_${app.packageName}")
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    DotAppIconBadge(
                                        app = app,
                                        getCachedIcon = getCachedIcon,
                                        loadIcon = loadIcon,
                                        monochrome = monochromeIcons,
                                        size = 36.dp,
                                        iconPackKey = iconPackKey
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = app.label,
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = stringResource(
                                                if (isOverflow) {
                                                    R.string.dock_overflow_badge
                                                } else {
                                                    R.string.dock_visible_badge
                                                }
                                            ),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (isOverflow) {
                                                MaterialTheme.colorScheme.secondary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (index > 0) {
                                        IconButton(
                                            onClick = { onMoveByDelta(app.componentKey, -1) },
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .testTag("dock_overflow_move_earlier_${app.packageName}")
                                        ) {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                                contentDescription = stringResource(
                                                    R.string.dock_move_earlier_cd,
                                                    app.label
                                                ),
                                                tint = MaterialTheme.colorScheme.onSurface
                                            )
                                        }
                                    }
                                    if (index < dockApps.lastIndex) {
                                        IconButton(
                                            onClick = { onMoveByDelta(app.componentKey, 1) },
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .testTag("dock_overflow_move_later_${app.packageName}")
                                        ) {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                                contentDescription = stringResource(
                                                    R.string.dock_move_later_cd,
                                                    app.label
                                                ),
                                                tint = MaterialTheme.colorScheme.onSurface
                                            )
                                        }
                                    }
                                    IconButton(
                                        onClick = { onMoveToHome(app) },
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("dock_overflow_move_home_${app.packageName}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Home,
                                            contentDescription = stringResource(
                                                R.string.dock_overflow_move_to_home_cd,
                                                app.label
                                            ),
                                            tint = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                    IconButton(
                                        onClick = { onRemoveFromDock(app) },
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("dock_overflow_remove_${app.packageName}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Close,
                                            contentDescription = stringResource(
                                                R.string.dock_remove_cd,
                                                app.label
                                            ),
                                            tint = MaterialTheme.colorScheme.secondary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
