package com.phonelauncher.app.ui.settings.accounts

import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.FloatingActionButtonMenu
import androidx.compose.material3.FloatingActionButtonMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleFloatingActionButton
import androidx.compose.material3.ToggleFloatingActionButtonDefaults.animateIcon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.AccountHead
import com.phonelauncher.app.ui.components.BrickDialog
import com.phonelauncher.app.ui.components.BrickField
import com.phonelauncher.app.ui.components.DialogButton
import com.phonelauncher.app.ui.components.ExpressiveMenu
import com.phonelauncher.app.ui.components.GroupRow
import com.phonelauncher.app.ui.components.IconAction
import com.phonelauncher.app.ui.components.IconPlace
import com.phonelauncher.app.ui.components.LoadingBox
import com.phonelauncher.app.ui.components.LocalLaunchCardHeight
import com.phonelauncher.app.ui.components.MainFab
import com.phonelauncher.app.ui.components.MenuEntry
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.PageScaffold
import com.phonelauncher.app.ui.components.Scale
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentedRow
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.focusRing
import com.phonelauncher.app.ui.components.group
import com.phonelauncher.app.ui.motion.AppMotion
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AuthError
import kotlinx.coroutines.launch

class AccountsActions(
    val onBack: () -> Unit,
    val onAddMicrosoft: () -> Unit,
    val onSkins: (String) -> Unit,
    val onDefault: (String) -> Unit,
    val onMove: (String, Int) -> Unit,
    val onRefresh: (String) -> Unit,
    val onRemove: (String) -> Unit,
    val onAddOffline: (String) -> Unit,
    val onClearOfflineError: () -> Unit,
    val onClearDefault: () -> Unit = {},
)

@Composable
fun AccountsRoute(vm: AccountsViewModel, onBack: () -> Unit, onAddMicrosoft: () -> Unit, onSkins: (String) -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val res = LocalResources.current
    var addingOffline by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(vm) {
        vm.events.collect { e ->
            when (e) {
                is AccountsEvent.Refreshed -> launch { snackbar.showSnackbar(res.getString(R.string.accounts_refreshed, e.name)) }
                is AccountsEvent.Failed -> launch { snackbar.showSnackbar(accountErrorText(res, e.error)) }
                AccountsEvent.OfflineAdded -> addingOffline = false
            }
        }
    }
    AccountsScreen(
        state,
        snackbar,
        AccountsActions(onBack, onAddMicrosoft, onSkins, vm::setDefault, vm::move, vm::refresh, vm::remove, vm::addOffline, vm::clearOfflineError, vm::clearDefault),
        addingOffline = addingOffline,
        onAddingOfflineChange = { addingOffline = it },
    )
}

/** Plain text for an account error; the auth module already words its Other errors for people. */
fun accountErrorText(res: Resources, e: AuthError): String = when (e) {
    is AuthError.Other -> e.message ?: res.getString(R.string.auth_other)
    is AuthError.Network -> res.getString(R.string.auth_network)
    is AuthError.NotConfigured -> res.getString(R.string.auth_not_configured)
    is AuthError.AppNotApproved -> res.getString(R.string.auth_not_approved)
    is AuthError.NoXboxAccount -> res.getString(R.string.auth_no_xbox)
    is AuthError.ChildAccount -> res.getString(R.string.auth_child)
    is AuthError.RegionUnavailable -> res.getString(R.string.auth_region)
    is AuthError.Cancelled -> res.getString(R.string.auth_cancelled)
    is AuthError.OfflineLocked -> res.getString(R.string.auth_offline_locked)
    is AuthError.InvalidOfflineName -> res.getString(R.string.offline_name_rule)
    is AuthError.TooManyRequests -> res.getString(R.string.auth_too_many_requests)
    is AuthError.SignInNeeded -> e.message ?: res.getString(R.string.auth_sign_in_needed)
}

@Composable
fun accountKindText(a: Account, isDefault: Boolean): String {
    val kind = stringResource(
        when {
            a.isOffline -> R.string.account_offline
            a.isDemo -> R.string.account_demo
            else -> R.string.account_microsoft
        },
    )
    return if (isDefault) stringResource(R.string.accounts_kind_default, kind) else kind
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AccountsScreen(
    state: AccountsUiState,
    snackbar: SnackbarHostState,
    actions: AccountsActions,
    addingOffline: Boolean = false,
    onAddingOfflineChange: (Boolean) -> Unit = {},
) {
    var removingId by rememberSaveable { mutableStateOf<String?>(null) }
    val removing = removingId?.let { id -> state.accounts.firstOrNull { it.id == id } }
    var fabOpen by rememberSaveable { mutableStateOf(false) }
    BackHandler(fabOpen) { fabOpen = false }
    val firstAdd = remember { FocusRequester() }
    val inputMode = LocalInputModeManager.current
    LaunchedEffect(fabOpen) {
        if (!fabOpen || inputMode.inputMode != InputMode.Keyboard) return@LaunchedEffect
        // The entries animate in, so they can take a few frames to accept focus.
        repeat(10) {
            withFrameNanos {}
            if (runCatching { firstAdd.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
        }
    }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val settleSpec = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    val currentAccounts by rememberUpdatedState(state.accounts)
    val currentOnMove by rememberUpdatedState(actions.onMove)
    // The dragged order is shown until the saved order comes back.
    var order by remember { mutableStateOf(state.accounts) }
    var dragged by remember { mutableStateOf<String?>(null) }
    var dragStartIndex by remember { mutableIntStateOf(-1) }
    var dragY by remember { mutableFloatStateOf(0f) }
    var settling by remember { mutableStateOf(false) }
    val settleY = remember { Animatable(0f) }
    LaunchedEffect(state.accounts) {
        val held = dragged
        if (held != null && !settling && state.accounts.any { it.id == held }) {
            order = keepingOrder(order, state.accounts) { it.id }
            dragStartIndex = state.accounts.indexOfFirst { it.id == held }
            return@LaunchedEffect
        }
        val sameOrder = state.accounts.map { it.id } == order.map { it.id }
        order = state.accounts
        if (!settling || !sameOrder) {
            dragged = null
            dragStartIndex = -1
            settling = false
            dragY = 0f
            settleY.snapTo(0f)
        }
    }
    fun drop() {
        val id = dragged ?: return
        val endIdx = order.indexOfFirst { it.id == id }
        val startIdx = if (dragStartIndex >= 0) dragStartIndex else currentAccounts.indexOfFirst { it.id == id }
        val by = if (endIdx >= 0 && startIdx >= 0) endIdx - startIdx else 0
        val fromY = dragY
        dragY = 0f
        if (by != 0) currentOnMove(id, by)
        settling = true
        scope.launch {
            settleY.snapTo(fromY)
            settleY.animateTo(0f, settleSpec)
            if (dragged == id) {
                dragged = null
                dragStartIndex = -1
                settling = false
            }
        }
    }
    val currentDrop by rememberUpdatedState(::drop)
    val launchCardHeight = LocalLaunchCardHeight.current
    PageScaffold(
        title = stringResource(R.string.accounts_title),
        onBack = actions.onBack,
        snackbarHost = { SnackbarHost(snackbar, Modifier.padding(bottom = Scale.BottomBar + launchCardHeight)) },
    ) { padding ->
        val swap = AppMotion.fadeThrough()
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            AnimatedContent(
                targetState = state.loading,
                transitionSpec = { swap },
                label = "accountsLoading",
                contentAlignment = Alignment.TopCenter,
                modifier = Modifier.fillMaxSize(),
            ) { loading ->
                if (loading) {
                    LoadingBox()
                } else {
                    LazyColumn(
                        state = list,
                        contentPadding = PaddingValues(start = PageMargin, end = PageMargin, top = Space.s, bottom = Scale.FabClearance + launchCardHeight),
                        verticalArrangement = Arrangement.spacedBy(SegmentGap),
                        modifier = Modifier.widthIn(max = Scale.PageMaxWidth).fillMaxSize(),
                    ) {
                        if (order.isEmpty()) {
                            group("accounts", null, rows = listOf(GroupRow("none") { seg -> SegmentedRow(seg, stringResource(R.string.accounts_none)) }))
                        } else {
                            itemsIndexed(order, key = { _, a -> "accounts-${a.id}" }, contentType = { _, _ -> "segment" }) { i, a ->
                                val lifted = a.id == dragged
                                val placement = with(AppMotion) { itemPlacement() }
                                Box(
                                    Modifier.zIndex(if (lifted) 1f else 0f)
                                        .then(
                                            if (lifted) Modifier.graphicsLayer { translationY = if (settling) settleY.value else dragY }
                                            else placement,
                                        ),
                                ) {
                                    AccountRow(
                                        Seg(i, order.size), a, a.id == state.defaultId, a.id in state.refreshing,
                                        first = i == 0, last = i == order.lastIndex,
                                        actions = actions, onAskRemove = { removingId = a.id },
                                        dragHandle = if (order.size < 2) null else Modifier.pointerInput(a.id) {
                                            detectDragGestures(
                                                onDragStart = {
                                                    val start = order.indexOfFirst { it.id == a.id }
                                                    if (start >= 0) {
                                                        settling = false
                                                        dragged = a.id
                                                        dragStartIndex = start
                                                        dragY = 0f
                                                    }
                                                },
                                                onDragEnd = { currentDrop() },
                                                onDragCancel = {
                                                    order = currentAccounts
                                                    dragged = null
                                                    dragStartIndex = -1
                                                    settling = false
                                                    dragY = 0f
                                                },
                                                onDrag = { change, amount ->
                                                    change.consume()
                                                    if (dragged != a.id) return@detectDragGestures
                                                    dragY += amount.y
                                                    val at = order.indexOfFirst { it.id == a.id }
                                                    if (at < 0) return@detectDragGestures
                                                    val pitch = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "accounts-${a.id}" }
                                                        ?.let { it.size + list.layoutInfo.mainAxisItemSpacing }?.toFloat() ?: return@detectDragGestures
                                                    val to = when {
                                                        dragY > pitch / 2 && at < order.lastIndex -> at + 1
                                                        dragY < -pitch / 2 && at > 0 -> at - 1
                                                        else -> return@detectDragGestures
                                                    }
                                                    order = order.toMutableList().apply { add(to, removeAt(at)) }
                                                    dragY -= (to - at) * pitch
                                                },
                                            )
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            val fabModifier = Modifier.align(Alignment.BottomEnd).padding(bottom = launchCardHeight)
            if (state.offlineUnlocked) {
                FloatingActionButtonMenu(
                    expanded = fabOpen,
                    modifier = fabModifier,
                    button = {
                        ToggleFloatingActionButton(
                            checked = fabOpen,
                            onCheckedChange = { fabOpen = it },
                            modifier = Modifier.focusRing(if (fabOpen) CircleShape else FloatingActionButtonDefaults.shape),
                        ) {
                            val icon = if (checkedProgress > 0.5f) Icons.Filled.Close else Icons.Filled.Add
                            Icon(
                                rememberVectorPainter(icon),
                                contentDescription = stringResource(R.string.accounts_add),
                                modifier = Modifier.animateIcon({ checkedProgress }),
                            )
                        }
                    },
                ) {
                    FloatingActionButtonMenuItem(
                        onClick = { fabOpen = false; actions.onAddMicrosoft() },
                        modifier = Modifier.focusRequester(firstAdd).focusRing(CircleShape),
                        icon = { Icon(Icons.Outlined.AccountCircle, null) },
                        text = { Text(stringResource(R.string.accounts_add_microsoft)) },
                    )
                    FloatingActionButtonMenuItem(
                        onClick = { fabOpen = false; onAddingOfflineChange(true) },
                        modifier = Modifier.focusRing(CircleShape),
                        icon = { Icon(Icons.Filled.Person, null) },
                        text = { Text(stringResource(R.string.accounts_add_offline)) },
                    )
                }
            } else {
                MainFab(
                    stringResource(R.string.accounts_add_microsoft),
                    Icons.Filled.Add,
                    onClick = actions.onAddMicrosoft,
                    modifier = fabModifier.padding(PageMargin),
                )
            }
        }
    }
    removing?.let { a ->
        BrickDialog(
            onDismissRequest = { removingId = null },
            title = stringResource(R.string.accounts_remove_title, a.username),
            confirmButton = {
                DialogButton(stringResource(R.string.accounts_remove_button), { removingId = null; actions.onRemove(a.id) }, destructive = true)
            },
            dismissButton = { DialogButton(stringResource(R.string.cancel), { removingId = null }) },
        )
    }
    if (addingOffline) {
        OfflineDialog(state, actions) { onAddingOfflineChange(false) }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AccountRow(
    seg: Seg,
    a: Account,
    isDefault: Boolean,
    refreshing: Boolean,
    first: Boolean,
    last: Boolean,
    actions: AccountsActions,
    onAskRemove: () -> Unit,
    dragHandle: Modifier?,
) {
    var menu by remember { mutableStateOf(false) }
    val hasSkins = a.ownsGame || a.isOffline
    val moveUp = stringResource(R.string.accounts_move_up)
    val moveDown = stringResource(R.string.accounts_move_down)
    // Big text leaves no room for the handle next to the name, so moving goes into the menu instead.
    val menuMoves = dragHandle != null && LocalDensity.current.fontScale > 1.3f
    SegmentedRow(
        seg = seg,
        headline = { Text(a.username, style = if (isDefault) MaterialTheme.typography.titleMediumEmphasized else MaterialTheme.typography.titleMedium) },
        supporting = { Text(accountKindText(a, isDefault)) },
        leading = {
            if (hasSkins) {
                val label = stringResource(R.string.accounts_manage_skins)
                Box(
                    Modifier.size(Scale.TouchTarget).clip(CircleShape).focusRing(CircleShape).clickable(onClickLabel = label, role = Role.Button) { actions.onSkins(a.id) },
                    contentAlignment = Alignment.Center,
                ) { AccountHead(a) }
            } else {
                AccountHead(a)
            }
        },
        trailing = {
            if (refreshing) {
                LoadingIndicator(Modifier.size(Scale.RowIcon))
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (dragHandle != null && !menuMoves) {
                        Box(dragHandle.size(Scale.TouchTarget), contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.DragHandle, stringResource(R.string.accounts_reorder, a.username))
                        }
                    }
                    Box {
                        IconAction(Icons.Filled.MoreVert, stringResource(R.string.accounts_more, a.username), { menu = true }, place = IconPlace.Segment)
                        ExpressiveMenu(
                            expanded = menu,
                            onDismissRequest = { menu = false },
                            entries = buildList {
                                if (isDefault) {
                                    add(MenuEntry(stringResource(R.string.accounts_unset_default)) { menu = false; actions.onClearDefault() })
                                } else {
                                    add(MenuEntry(stringResource(R.string.accounts_set_default)) { menu = false; actions.onDefault(a.id) })
                                }
                                if (!a.isOffline) add(MenuEntry(stringResource(R.string.accounts_refresh)) { menu = false; actions.onRefresh(a.id) })
                                if (hasSkins) add(MenuEntry(stringResource(R.string.accounts_manage_skins)) { menu = false; actions.onSkins(a.id) })
                                if (menuMoves && !first) add(MenuEntry(moveUp) { menu = false; actions.onMove(a.id, -1) })
                                if (menuMoves && !last) add(MenuEntry(moveDown) { menu = false; actions.onMove(a.id, 1) })
                                add(MenuEntry(stringResource(R.string.accounts_remove, a.username), destructive = true) { menu = false; onAskRemove() })
                            },
                        )
                    }
                }
            }
        },
        onClick = { actions.onDefault(a.id) },
        modifier = Modifier.semantics {
            role = Role.RadioButton
            selected = isDefault
            customActions = listOfNotNull(
                if (first) null else CustomAccessibilityAction(moveUp) { actions.onMove(a.id, -1); true },
                if (last) null else CustomAccessibilityAction(moveDown) { actions.onMove(a.id, 1); true },
            )
        },
    )
}

@Composable
private fun OfflineDialog(state: AccountsUiState, actions: AccountsActions, onClose: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    val dismiss = { actions.onClearOfflineError(); onClose() }
    val submit = { if (name.isNotBlank() && !state.addingOffline) actions.onAddOffline(name) }
    BrickDialog(
        onDismissRequest = dismiss,
        title = stringResource(R.string.accounts_add_offline),
        text = {
            val error = state.offlineError
            BrickField(
                value = name,
                onValueChange = { name = it.take(16); actions.onClearOfflineError() },
                label = stringResource(R.string.accounts_username),
                singleLine = true,
                isError = error != null,
                supportingText = if (error != null) accountErrorText(LocalResources.current, error) else stringResource(R.string.offline_name_rule),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
            )
        },
        confirmButton = {
            DialogButton(stringResource(R.string.accounts_add_button), submit, enabled = name.isNotBlank() && !state.addingOffline)
        },
        dismissButton = { DialogButton(stringResource(R.string.cancel), dismiss) },
    )
}

/** [fresh]'s items in [shown]'s order, with ones [shown] lacks at the end, so a list update can't undo a drag in progress. */
internal fun <T> keepingOrder(shown: List<T>, fresh: List<T>, id: (T) -> Any): List<T> {
    val byId = fresh.associateBy(id)
    val kept = shown.mapNotNull { byId[id(it)] }
    val keptIds = kept.mapTo(HashSet()) { id(it) }
    return kept + fresh.filter { id(it) !in keptIds }
}
