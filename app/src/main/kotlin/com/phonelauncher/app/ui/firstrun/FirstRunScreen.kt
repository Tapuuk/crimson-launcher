package com.phonelauncher.app.ui.firstrun

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.motion.AppMotion
import com.phonelauncher.app.ui.components.BrickCard
import com.phonelauncher.app.ui.components.BrickField
import com.phonelauncher.app.ui.components.IconBadge
import com.phonelauncher.app.ui.components.IconPlace
import com.phonelauncher.app.ui.components.MainButton
import com.phonelauncher.app.ui.components.Scale
import com.phonelauncher.app.ui.components.SecondaryButton
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentedBox
import com.phonelauncher.app.ui.components.SegmentedRow
import com.phonelauncher.app.ui.components.shortWindow
import com.phonelauncher.app.ui.text.graphicsModeName
import com.phonelauncher.app.ui.text.megabytesText
import com.phonelauncher.app.ui.theme.LauncherSurfaces
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AuthError
import kotlinx.coroutines.flow.collectLatest

@Composable
fun FirstRunRoute(vm: FirstRunViewModel, onDone: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val done by rememberUpdatedState(onDone)
    LaunchedEffect(vm) { vm.finished.collect { done() } }
    val step = state.step ?: return
    BackHandler(enabled = step > 0) { vm.back() }
    FirstRunScreen(
        state = state,
        step = step,
        signIn = signInCallbacks(vm),
        onNext = vm::next,
        onScan = vm::scan,
        onFinish = vm::finish,
    )
}

class SignInCallbacks(
    val onSignIn: () -> Unit,
    val onCancel: () -> Unit,
    val onOfflineName: (String) -> Unit,
    val onPlayOffline: () -> Unit,
    val onUseCode: () -> Unit = {},
    val onBrowserOpened: () -> Unit = {},
    val onWebRedirect: (String) -> Unit = {},
    val onWebFailed: () -> Unit = {},
)

fun signInCallbacks(vm: FirstRunViewModel) =
    SignInCallbacks(vm::signIn, vm::cancelSignIn, vm::setOfflineName, vm::playOffline, vm::signInWithCode, vm::browserOpened, vm::webSignInRedirect, vm::webSignInFailed)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun FirstRunScreen(
    state: FirstRunUiState,
    step: Int,
    signIn: SignInCallbacks,
    onNext: () -> Unit,
    onScan: () -> Unit,
    onFinish: () -> Unit,
) {
    Surface(color = LauncherSurfaces.page, modifier = Modifier.fillMaxSize()) {
        val forward = AppMotion.axisX(true)
        val back = AppMotion.axisX(false)
        AnimatedContent(
            targetState = step,
            transitionSpec = { if (targetState > initialState) forward else back },
            label = "firstRunStep",
        ) { s ->
            if (s == 0) WelcomeStep(state, signIn, onNext) else PhoneStep(state, onScan, onFinish)
        }
    }
}

/** A step: a full-bleed hero on top in portrait, or a 2-column layout in landscape. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun StepLayout(
    hero: @Composable ColumnScope.() -> Unit,
    actions: @Composable ColumnScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (shortWindow()) {
        Row(
            Modifier
                .fillMaxSize()
                .imePadding()
                .safeDrawingPadding()
                .padding(horizontal = Space.l, vertical = Space.m),
            horizontalArrangement = Arrangement.spacedBy(Space.xl),
        ) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                shape = MaterialTheme.shapes.extraLargeIncreased,
                modifier = Modifier.weight(1f).fillMaxHeight(),
            ) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(Space.xl),
                    verticalArrangement = Arrangement.spacedBy(Space.m),
                    content = hero,
                )
            }
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = Space.s),
                    verticalArrangement = Arrangement.spacedBy(Space.m),
                    content = content,
                )
                Column(
                    Modifier.fillMaxWidth().padding(top = Space.s),
                    verticalArrangement = Arrangement.spacedBy(Space.s),
                    content = actions,
                )
            }
        }
        return
    }
    Column(Modifier.fillMaxSize().imePadding().navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                shape = RoundedCornerShape(bottomStart = 48.dp, bottomEnd = 48.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(contentAlignment = Alignment.TopCenter) {
                    Column(
                        Modifier.widthIn(max = Scale.NarrowPageMaxWidth).fillMaxWidth().statusBarsPadding().padding(start = Space.xl, end = Space.xl, top = Space.card, bottom = Space.xl),
                        verticalArrangement = Arrangement.spacedBy(Space.m),
                        content = hero,
                    )
                }
            }
            Column(
                Modifier.widthIn(max = Scale.NarrowPageMaxWidth).fillMaxWidth().padding(Space.l),
                verticalArrangement = Arrangement.spacedBy(Space.l),
                content = content,
            )
        }
        Column(
            Modifier.widthIn(max = Scale.NarrowPageMaxWidth).fillMaxWidth().padding(start = Space.xl, end = Space.xl, top = Space.s, bottom = Space.l),
            verticalArrangement = Arrangement.spacedBy(Space.s),
            content = actions,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun WelcomeStep(state: FirstRunUiState, signIn: SignInCallbacks, onNext: () -> Unit) {
    val step = state.signIn
    val account = state.account
    val signingIn = step is SignInStep.Starting || step is SignInStep.InBrowser || step == SignInStep.Completing
    StepLayout(
        hero = {
            Surface(
                shape = MaterialShapes.Cookie9Sided.toShape(),
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                modifier = Modifier.size(if (shortWindow()) 72.dp else 96.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Image(painterResource(R.drawable.logo_block), contentDescription = null, modifier = Modifier.size(if (shortWindow()) 52.dp else 72.dp))
                }
            }
            Text(
                stringResource(R.string.first_welcome),
                style = if (shortWindow()) MaterialTheme.typography.headlineLargeEmphasized else MaterialTheme.typography.displayMediumEmphasized,
            )
            Text(stringResource(R.string.first_welcome_body), style = MaterialTheme.typography.bodyLarge)
        },
        actions = {
            when {
                account != null -> MainButton(stringResource(R.string.first_next), onNext, Modifier.fillMaxWidth())
                step is SignInStep.ShowCode -> SecondaryButton(stringResource(R.string.first_not_now), onNext, Modifier.fillMaxWidth())
                else -> {
                    MainButton(stringResource(R.string.signin_microsoft), signIn.onSignIn, Modifier.fillMaxWidth(), enabled = !signingIn, busy = step is SignInStep.Starting)
                    SecondaryButton(stringResource(R.string.first_not_now), onNext, Modifier.fillMaxWidth())
                }
            }
        },
    ) {
        SignInStatus(state, signIn)
    }
}

/** Sign in with Microsoft (browser, or a code) and, once unlocked, offline players. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SignInPanel(state: FirstRunUiState, cb: SignInCallbacks) {
    val step = state.signIn
    val signingIn = step is SignInStep.Starting || step is SignInStep.InBrowser || step == SignInStep.Completing
    Column(verticalArrangement = Arrangement.spacedBy(Space.l)) {
        if (state.account == null && step !is SignInStep.ShowCode) {
            MainButton(
                stringResource(R.string.signin_microsoft),
                cb.onSignIn,
                Modifier.fillMaxWidth(),
                enabled = !signingIn,
                busy = step is SignInStep.Starting,
            )
        }
        SignInStatus(state, cb)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SignInStatus(state: FirstRunUiState, cb: SignInCallbacks) {
    val context = LocalContext.current
    val pending = state.signIn
    LaunchedEffect(pending) {
        if (pending is SignInStep.InBrowser && !pending.opened) {
            openUrl(context, pending.url)
            cb.onBrowserOpened()
        }
    }
    val swap = AppMotion.fadeThrough()
    (pending as? SignInStep.InApp)?.let { WebSignInDialog(it.url, it.redirectUri, cb.onWebRedirect, cb.onWebFailed, cb.onCancel) }
    AnimatedContent(
        targetState = state.account to state.signIn,
        contentKey = { (a, s) -> (a?.id ?: "none") + s::class.simpleName },
        transitionSpec = { swap },
        label = "signIn",
    ) { (acc, step) ->
        when {
            acc != null -> AccountCard(acc)
            step is SignInStep.InBrowser || step == SignInStep.Completing -> BrickCard {
                Column(verticalArrangement = Arrangement.spacedBy(Space.l)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LoadingIndicator(Modifier.size(Scale.RowIcon))
                        Spacer(Modifier.size(Space.m))
                        Text(
                            stringResource(if (step == SignInStep.Completing) R.string.signin_finishing else R.string.signin_in_browser),
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (step is SignInStep.InBrowser) {
                        Row(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                            SecondaryButton(cb.onUseCode, Modifier.weight(1f)) {
                                Text(stringResource(R.string.signin_use_code), maxLines = 1, autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = MaterialTheme.typography.labelLarge.fontSize))
                            }
                            SecondaryButton({ openUrl(context, step.url) }, Modifier.weight(1f)) {
                                Text(stringResource(R.string.signin_open_again), maxLines = 1, autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = MaterialTheme.typography.labelLarge.fontSize))
                            }
                        }
                        SecondaryButton(stringResource(R.string.cancel), cb.onCancel, Modifier.align(Alignment.End))
                    }
                }
            }
            step is SignInStep.ShowCode -> BrickCard {
                Column(verticalArrangement = Arrangement.spacedBy(Space.l)) {
                    Text(stringResource(R.string.signin_code_title), style = MaterialTheme.typography.titleMediumEmphasized)
                    Text(
                        step.code,
                        style = MaterialTheme.typography.displayMediumEmphasized,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        autoSize = TextAutoSize.StepBased(minFontSize = 20.sp, maxFontSize = MaterialTheme.typography.displayMedium.fontSize),
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                    )
                    val clipboard = LocalClipboardManager.current
                    var copied by remember(step.code) { mutableStateOf(false) }
                    LaunchedEffect(copied) {
                        if (copied) {
                            kotlinx.coroutines.delay(2000)
                            copied = false
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                        SecondaryButton(
                            stringResource(if (copied) R.string.signin_copied else R.string.signin_copy),
                            {
                                clipboard.setText(AnnotatedString(step.code))
                                copied = true
                            },
                            Modifier.weight(1f),
                            icon = if (copied) Icons.Filled.Check else Icons.Filled.ContentCopy,
                        )
                        MainButton(stringResource(R.string.signin_open_page), { openUrl(context, step.url) }, Modifier.weight(1f), icon = Icons.Filled.OpenInNew)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LoadingIndicator(Modifier.size(Scale.RowIcon))
                        Spacer(Modifier.size(Space.s))
                        Text(stringResource(R.string.signin_waiting), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        SecondaryButton(stringResource(R.string.cancel), cb.onCancel)
                    }
                }
            }
            else -> Column(verticalArrangement = Arrangement.spacedBy(Space.l)) {
                if (step is SignInStep.Failed) {
                    SegmentedRow(
                        seg = Seg.Single,
                        headline = { Text(authErrorText(step.error), style = MaterialTheme.typography.bodyLarge) },
                        leading = {
                            IconBadge(Icons.Filled.Warning, container = MaterialTheme.colorScheme.errorContainer, content = MaterialTheme.colorScheme.onErrorContainer)
                        },
                    )
                }
                AnimatedVisibility(state.offlineUnlocked, enter = AppMotion.expandIn(), exit = AppMotion.collapseOut()) { OfflinePanel(state, cb) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun OfflinePanel(state: FirstRunUiState, cb: SignInCallbacks) {
    val panel = remember { BringIntoViewRequester() }
    var nameFocused by remember { mutableStateOf(false) }
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    // Keeps the Play offline button above the keyboard while it slides in, not just the field.
    LaunchedEffect(nameFocused) {
        if (nameFocused) snapshotFlow { ime.getBottom(density) }.collectLatest { panel.bringIntoView() }
    }
    SegmentedBox(Seg.Single, contentPadding = PaddingValues(Space.card)) {
        Column(Modifier.bringIntoViewRequester(panel), verticalArrangement = Arrangement.spacedBy(Space.m)) {
            Text(stringResource(R.string.offline_title), style = MaterialTheme.typography.titleMediumEmphasized)
            Text(stringResource(R.string.offline_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            BrickField(
                value = state.offlineName,
                onValueChange = cb.onOfflineName,
                label = stringResource(R.string.offline_name),
                isError = state.offlineError || state.offlineFailed || state.offlineNameTooLong,
                supportingText = stringResource(
                    when {
                        state.offlineFailed -> R.string.offline_failed
                        state.offlineNameTooLong -> R.string.offline_name_too_long
                        else -> R.string.offline_name_rule
                    },
                ),
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { cb.onPlayOffline() }),
                place = IconPlace.Segment,
                modifier = Modifier.fillMaxWidth().onFocusChanged { nameFocused = it.isFocused },
            )
            SecondaryButton(stringResource(R.string.offline_play), cb.onPlayOffline, Modifier.fillMaxWidth(), enabled = state.offlineNameValid)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AccountCard(account: Account) {
    SegmentedRow(
        seg = Seg.Single,
        headline = { Text(stringResource(R.string.signin_done, account.username), style = MaterialTheme.typography.titleMediumEmphasized) },
        supporting = { AccountKindLabel(account) },
        leading = {
            IconBadge(
                Icons.Filled.CheckCircle,
                container = MaterialTheme.colorScheme.primaryContainer,
                content = MaterialTheme.colorScheme.onPrimaryContainer,
                shape = MaterialShapes.Cookie4Sided.toShape(),
            )
        },
    )
}

@Composable
fun AccountKindLabel(account: Account) {
    val text = when {
        account.isOffline -> stringResource(R.string.account_offline)
        account.isDemo -> stringResource(R.string.account_demo)
        else -> stringResource(R.string.account_microsoft)
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest, shape = MaterialTheme.shapes.small, modifier = Modifier.padding(top = Space.xs)) {
        Text(text, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = Space.s, vertical = SegmentGap))
    }
}

@Composable
fun authErrorText(e: AuthError): String = when (e) {
    is AuthError.NotConfigured -> stringResource(R.string.auth_not_configured)
    is AuthError.AppNotApproved -> stringResource(R.string.auth_not_approved)
    is AuthError.NoXboxAccount -> stringResource(R.string.auth_no_xbox)
    is AuthError.ChildAccount -> stringResource(R.string.auth_child)
    is AuthError.RegionUnavailable -> stringResource(R.string.auth_region)
    is AuthError.Cancelled -> stringResource(R.string.auth_cancelled)
    is AuthError.Network -> stringResource(R.string.auth_network)
    is AuthError.OfflineLocked -> stringResource(R.string.auth_offline_locked)
    is AuthError.InvalidOfflineName -> stringResource(R.string.offline_name_rule)
    is AuthError.TooManyRequests -> stringResource(R.string.auth_too_many_requests)
    is AuthError.SignInNeeded -> e.message?.takeIf { it.isNotBlank() } ?: stringResource(R.string.auth_sign_in_needed)
    is AuthError.Other -> e.message?.takeIf { it.isNotBlank() } ?: stringResource(R.string.auth_other)
}

fun openUrl(context: Context, url: String) {
    try {
        CustomTabsIntent.Builder().build().launchUrl(context, Uri.parse(url))
    } catch (_: ActivityNotFoundException) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, R.string.no_browser, Toast.LENGTH_LONG).show()
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PhoneStep(state: FirstRunUiState, onScan: () -> Unit, onFinish: () -> Unit) {
    LaunchedEffect(Unit) { if (state.phone == null) onScan() }
    val p = state.phone
    StepLayout(
        hero = {
            IconBadge(
                Icons.Filled.PhoneAndroid,
                container = MaterialTheme.colorScheme.primary,
                content = MaterialTheme.colorScheme.onPrimary,
                shape = MaterialShapes.Cookie9Sided.toShape(),
                size = 96.dp,
            )
            Text(stringResource(R.string.first_phone_title), style = MaterialTheme.typography.displayMediumEmphasized)
            Text(stringResource(R.string.first_phone_body), style = MaterialTheme.typography.bodyLarge)
        },
        actions = {
            when {
                p != null -> MainButton(stringResource(R.string.first_start), onFinish, Modifier.fillMaxWidth())
                state.scanFailed -> {
                    MainButton(stringResource(R.string.try_again), onScan, Modifier.fillMaxWidth())
                    SecondaryButton(stringResource(R.string.first_skip_scan), onFinish, Modifier.fillMaxWidth())
                }
            }
        },
    ) {
        val scanSwap = AppMotion.fadeThrough()
        AnimatedContent(targetState = p, contentKey = { it == null }, transitionSpec = { scanSwap }, label = "scan") { phone ->
            when {
                phone == null && state.scanFailed -> SegmentedRow(
                    seg = Seg.Single,
                    headline = { Text(stringResource(R.string.first_scan_failed), style = MaterialTheme.typography.bodyLarge) },
                    leading = { IconBadge(Icons.Filled.Warning, container = MaterialTheme.colorScheme.errorContainer, content = MaterialTheme.colorScheme.onErrorContainer) },
                )
                phone == null -> Column(
                    Modifier.fillMaxWidth().padding(vertical = Space.xxl),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Space.l),
                ) {
                    ContainedLoadingIndicator(Modifier.size(88.dp))
                    Text(stringResource(R.string.first_scanning), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
                }
                else -> {
                    val rows = if (phone.tooLowForMods) 3 else 2
                    Column(verticalArrangement = Arrangement.spacedBy(SegmentGap)) {
                        SegmentedRow(
                            seg = Seg(0, rows),
                            headline = {
                                Text(
                                    stringResource(R.string.first_phone_summary_plain, megabytesText(phone.heapMb)),
                                    style = MaterialTheme.typography.titleLargeEmphasized,
                                )
                            },
                            leading = {
                                IconBadge(
                                    Icons.Filled.PhoneAndroid,
                                    container = MaterialTheme.colorScheme.secondaryContainer,
                                    content = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                            },
                        )
                        SegmentedRow(
                            seg = Seg(1, rows),
                            headline = {
                                Text(
                                    stringResource(R.string.first_phone_renderer, graphicsModeName(phone.graphicsMode)),
                                    style = MaterialTheme.typography.titleLargeEmphasized,
                                )
                            },
                            leading = {
                                IconBadge(
                                    Icons.Filled.Speed,
                                    container = MaterialTheme.colorScheme.secondaryContainer,
                                    content = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                            },
                        )
                        if (phone.tooLowForMods) {
                            SegmentedRow(
                                seg = Seg(2, rows),
                                headline = { Text(stringResource(R.string.first_low_ram), style = MaterialTheme.typography.bodyLarge) },
                                leading = {
                                    IconBadge(Icons.Filled.Warning, container = MaterialTheme.colorScheme.errorContainer, content = MaterialTheme.colorScheme.onErrorContainer)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
