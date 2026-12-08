package com.decio.skipii

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Full-screen Android TV dialog for "Sign in with your phone":
 * - Title "Sign in with your phone"
 * - Subtitle "Open Skipii on your phone and tap Sign in a TV"
 * - Large 4-digit pairing code (from CastPairingManager) + 2-minute countdown
 * - D-pad focusable Cancel button (plus New code when expired)
 * - Compact backup QR code below Cancel encoding `{"v":1,"host":ip,"port":port,"tvId":id,"code":code}`
 */
@Composable
fun TvPhoneSignInDialog(
    tvId: String,
    lanIp: String?,
    port: Int,
    challenge: PairingChallenge?,
    awaitingSession: Boolean,
    keyFingerprint: String?,
    tvName: String,
    onNewCode: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cancelFocus = remember { FocusRequester() }
    val newCodeFocus = remember { FocusRequester() }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(challenge?.code, challenge?.expiresAtMs) {
        while (challenge != null) {
            nowMs = System.currentTimeMillis()
            if (nowMs >= challenge.expiresAtMs) break
            delay(500L)
        }
    }
    // "New code" is the safe default: one stray OK press shouldn't close the whole dialog.
    LaunchedEffect(Unit) {
        newCodeFocus.focusWhenReady()
    }
    // While a phone is sending the session "New code" disappears; keep focus on something that exists.
    LaunchedEffect(awaitingSession) {
        if (awaitingSession) cancelFocus.focusWhenReady()
    }
    BackHandler(onBack = onCancel)

    val qrDescription = stringResource(R.string.tv_signin_dialog_qr_desc)
    val remainingSec = challenge?.let { ((it.expiresAtMs - nowMs).coerceAtLeast(0L) / 1000L) } ?: 0L
    val expired = challenge != null && remainingSec <= 0L && !awaitingSession
    val countdownText = remember(remainingSec) {
        val m = remainingSec / 60L
        val s = remainingSec % 60L
        "%d:%02d".format(m, s)
    }

    val qrPayloadJson = remember(tvId, tvName, lanIp, port, challenge?.code, expired, awaitingSession, keyFingerprint) {
        val code = challenge?.code
        if (!awaitingSession && !expired && !lanIp.isNullOrBlank() && port in 1..65535 && tvId.isNotBlank() &&
            code != null && !keyFingerprint.isNullOrBlank()
        ) {
            TvSignInQrPayload(
                host = lanIp,
                port = port,
                tvId = tvId,
                code = code,
                keyFingerprint = keyFingerprint,
                tvName = tvName.take(TvSignInQrPayload.MAX_NAME_CHARS),
            ).toJsonString()
        } else {
            null
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xF508090D))
            .trapFocus()
            .padding(horizontal = 48.dp, vertical = 28.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 800.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(CinematicColors.SurfaceSecondary)
                .padding(horizontal = 40.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Smartphone,
                    contentDescription = null,
                    tint = CinematicColors.AccentRed,
                    modifier = Modifier.size(30.dp),
                )
                Text(
                    text = stringResource(R.string.tv_signin_dialog_title),
                    color = CinematicColors.TextPrimary,
                    fontFamily = RoundedHeavy,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 28.sp,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.tv_signin_dialog_subtitle),
                color = CinematicColors.TextSecondary,
                fontSize = 17.sp,
                lineHeight = 23.sp,
                textAlign = TextAlign.Center,
            )

            Spacer(Modifier.height(22.dp))

            if (awaitingSession) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.padding(vertical = 18.dp),
                ) {
                    CircularProgressIndicator(
                        color = CinematicColors.AccentRed,
                        strokeWidth = 3.dp,
                        modifier = Modifier.size(28.dp),
                    )
                    Text(
                        text = stringResource(R.string.tv_signin_dialog_completing),
                        color = CinematicColors.TextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                    )
                }
            } else {
                val digits = challenge?.code?.padEnd(4, '-') ?: "----"
                Row(
                    horizontalArrangement = Arrangement.spacedBy(36.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            digits.take(4).forEach { ch ->
                                Box(
                                    modifier = Modifier
                                        .size(width = 76.dp, height = 88.dp)
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(CinematicColors.CardElevated),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = ch.toString(),
                                        color = if (expired) CinematicColors.TextMuted else CinematicColors.TextPrimary,
                                        fontFamily = RoundedHeavy,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 44.sp,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = if (expired) {
                                stringResource(R.string.tv_signin_dialog_expired)
                            } else {
                                stringResource(R.string.tv_signin_dialog_countdown, countdownText)
                            },
                            color = if (expired) CinematicColors.AccentRed else CinematicColors.TextSecondary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (qrPayloadJson != null) {
                            Spacer(Modifier.height(10.dp))
                            Text(
                                text = stringResource(R.string.tv_signin_dialog_qr_caption),
                                color = CinematicColors.TextSecondary,
                                fontSize = 15.sp,
                                lineHeight = 20.sp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.widthIn(max = 352.dp),
                            )
                        }
                    }
                    if (qrPayloadJson != null) {
                        // Big enough to scan from the couch, drawn as squares (sharp at any size); the white border is its quiet zone.
                        Box(
                            modifier = Modifier
                                .size(240.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color.White)
                                .padding(16.dp)
                                .semantics { contentDescription = qrDescription },
                        ) {
                            QrCode(qrPayloadJson, Modifier.fillMaxSize().testTag("tv_signin_qr"))
                        }
                    }
                }
            }

            Spacer(Modifier.height(20.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                if (!awaitingSession) {
                    CinematicPrimaryButton(
                        text = stringResource(R.string.tv_cast_dialog_new_code),
                        icon = Icons.Rounded.Refresh,
                        accent = true,
                        onClick = onNewCode,
                        focusRequester = newCodeFocus,
                        modifier = Modifier.testTag("tv_signin_new_code_button"),
                    )
                }
                CinematicPrimaryButton(
                    text = stringResource(R.string.tv_signin_dialog_cancel),
                    icon = Icons.Rounded.Close,
                    accent = false,
                    onClick = onCancel,
                    focusRequester = cancelFocus,
                    modifier = Modifier.testTag("tv_signin_cancel_button"),
                )
            }

        }
    }
}

@Composable
private fun QrCode(content: String, modifier: Modifier = Modifier) {
    // Level L keeps the pattern coarse (fewer, bigger squares), which scans best off a TV screen at a distance.
    val matrix = remember(content) {
        runCatching {
            QRCodeWriter().encode(
                content, BarcodeFormat.QR_CODE, 1, 1,
                mapOf(
                    EncodeHintType.MARGIN to 0,
                    EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L,
                    EncodeHintType.CHARACTER_SET to "UTF-8",
                ),
            )
        }.getOrNull()
    }
    if (matrix == null) return
    Canvas(modifier) {
        val n = matrix.width
        val cell = size.minDimension / n
        for (y in 0 until n) for (x in 0 until n) {
            if (matrix.get(x, y)) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.6f, cell + 0.6f))
        }
    }
}

/**
 * Phone-side "Sign in a TV" bottom sheet (launched from Settings or the account sheet).
 * - When signed out: shows "Sign in on your phone first" with a button opening the existing SignInScreen.
 * - When signed in: discovers Skipii TVs on Wi-Fi, lets the user pick a TV and enter its 4-digit code,
 *   or tap "Scan QR instead" (using Google Play Services Code Scanner with zero camera permission).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhoneSignInTvSheet(
    onOpenSignIn: () -> Unit,
    onMessage: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val c = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val signedIn = Account.signedIn && !People.isGuest

    var selectedTv by remember { mutableStateOf<DiscoveredTv?>(null) }
    var codeInput by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf<String?>(null) }
    var localError by remember { mutableStateOf<String?>(null) }
    var transferring by remember { mutableStateOf(false) }
    // A scanned TV code waits here until the person confirms; nothing is sent before that.
    var pendingQr by remember { mutableStateOf<TvSignInQrPayload?>(null) }

    DisposableEffect(signedIn) {
        if (signedIn) {
            TvCastClient.errorMessage = null
            TvCastClient.startDiscovery(context)
        }
        onDispose {
            if (signedIn) TvCastClient.stopDiscovery()
        }
    }

    fun submitCodeForTv(tv: DiscoveredTv, code: String, expectedKeyFingerprint: String? = null) {
        if (transferring) return
        val sessionJson = Account.exportSession()
        if (sessionJson == null) {
            val msg = str(R.string.phone_signin_tv_need_account_title)
            localError = msg
            onMessage(msg)
            return
        }
        transferring = true
        localError = null
        statusText = str(R.string.phone_signin_tv_sending, tv.name)
        scope.launch {
            val result = TvCastClient.confirmPairingAndPushSignIn(tv, code, sessionJson, expectedKeyFingerprint)
            transferring = false
            statusText = null
            when (result) {
                is TvCastClient.SignInPushResult.Success -> {
                    onMessage(str(R.string.phone_signin_tv_success, result.tvName, result.accountName))
                    onDismiss()
                }
                is TvCastClient.SignInPushResult.Error -> {
                    localError = result.message
                    onMessage(result.message)
                }
            }
        }
    }

    fun launchQrScanner() {
        if (transferring) return
        localError = null
        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .enableAutoZoom()
            .build()
        runCatching {
            GmsBarcodeScanning.getClient(context, options)
                .startScan()
                .addOnSuccessListener { barcode ->
                    val parsed = TvSignInQrPayload.parse(barcode.rawValue)
                    if (parsed == null) {
                        val msg = str(R.string.phone_signin_tv_qr_invalid)
                        localError = msg
                        onMessage(msg)
                        return@addOnSuccessListener
                    }
                    // Don't send anything yet: show which TV this is and let the person confirm.
                    pendingQr = parsed
                }
                .addOnFailureListener {
                    val msg = str(R.string.phone_signin_tv_qr_unavailable)
                    localError = msg
                    onMessage(msg)
                }
        }.onFailure {
            val msg = str(R.string.phone_signin_tv_qr_unavailable)
            localError = msg
            onMessage(msg)
        }
    }

    pendingQr?.let { qr ->
        val existing = TvCastClient.discoveredTvs.firstOrNull { it.id == qr.tvId }
        val shownName = existing?.name ?: qr.tvName.ifBlank { "Skipii TV" }
        AlertDialog(
            onDismissRequest = { pendingQr = null },
            title = { Text(stringResource(R.string.phone_signin_tv_confirm_title)) },
            text = { Text(stringResource(R.string.phone_signin_tv_confirm_body, shownName, qr.host)) },
            confirmButton = {
                TextButton(onClick = {
                    pendingQr = null
                    val tv = DiscoveredTv(
                        id = qr.tvId,
                        name = shownName,
                        host = qr.host,
                        port = qr.port,
                        serviceName = existing?.serviceName ?: "qr-${qr.tvId}",
                    )
                    selectedTv = tv
                    codeInput = qr.code
                    // The fingerprint from the TV's screen is checked against the key the TV later hands over.
                    submitCodeForTv(tv, qr.code, qr.keyFingerprint)
                }) { Text(stringResource(R.string.phone_signin_tv_confirm_yes)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingQr = null }) { Text(stringResource(R.string.tv_signin_dialog_cancel)) }
            },
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = c.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Sheet title header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(c.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Tv, null, tint = c.onPrimaryContainer, modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.phone_signin_tv_title),
                        fontFamily = RoundedHeavy,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 20.sp,
                        color = c.onSurface,
                    )
                    val sub = if (signedIn) {
                        stringResource(R.string.phone_signin_tv_as_account, Account.profile?.name.orEmpty())
                    } else {
                        stringResource(R.string.phone_signin_tv_subtitle)
                    }
                    Text(
                        text = sub,
                        color = c.onSurfaceVariant,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (!signedIn) {
                SignedOutPhonePrompt(
                    isGuest = People.isGuest,
                    onOpenSignIn = {
                        onDismiss()
                        onOpenSignIn()
                    },
                )
                return@Column
            }

            val errorToShow = localError ?: TvCastClient.errorMessage
            if (!errorToShow.isNullOrBlank()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(c.errorContainer)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = errorToShow,
                        color = c.onErrorContainer,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            val activeTv = selectedTv
            when {
                transferring -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(c.surfaceContainer)
                            .padding(20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        CircularProgressIndicator(strokeWidth = 2.5.dp, modifier = Modifier.size(24.dp))
                        Text(
                            text = statusText ?: stringResource(R.string.tv_signin_dialog_completing),
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            color = c.onSurface,
                        )
                    }
                }

                !TvCastClient.hasLan -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(c.surfaceContainer)
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Rounded.WifiOff, null, tint = c.onSurfaceVariant, modifier = Modifier.size(30.dp))
                        Text(stringResource(R.string.cast_no_lan_title), fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Text(
                            stringResource(R.string.cast_no_lan_body),
                            color = c.onSurfaceVariant,
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(4.dp))
                        PhoneSignInActionButton(
                            label = stringResource(R.string.cast_retry),
                            icon = Icons.Rounded.Refresh,
                            primary = true,
                            onClick = { TvCastClient.restartDiscovery(context) },
                        )
                    }
                }

                activeTv != null -> {
                    PhoneSignInCodeStep(
                        tv = activeTv,
                        code = codeInput,
                        busy = TvCastClient.busy || transferring,
                        onCodeChange = { codeInput = it.filter(Char::isDigit).take(4); localError = null },
                        onSubmit = { submitCodeForTv(activeTv, codeInput) },
                        onRequestNewCode = {
                            scope.launch {
                                localError = null
                                TvCastClient.requestPairingCode(activeTv, forceNew = true)
                            }
                        },
                        onBack = {
                            selectedTv = null
                            codeInput = ""
                            localError = null
                            TvCastClient.cancelPairing()
                        },
                    )
                }

                else -> {
                    PhoneSignInTvListStep(
                        tvs = TvCastClient.discoveredTvs,
                        scanning = TvCastClient.scanning,
                        busy = TvCastClient.busy,
                        onSelectTv = { tv ->
                            scope.launch {
                                localError = null
                                codeInput = ""
                                val ok = TvCastClient.requestPairingCode(tv, forceNew = false)
                                if (ok) {
                                    selectedTv = tv
                                } else {
                                    localError = TvCastClient.errorMessage
                                }
                            }
                        },
                        onScanQr = ::launchQrScanner,
                        onRescan = { TvCastClient.restartDiscovery(context) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SignedOutPhonePrompt(
    isGuest: Boolean,
    onOpenSignIn: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(c.surfaceContainer)
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(Icons.Rounded.AccountCircle, null, tint = c.primary, modifier = Modifier.size(38.dp))
        Text(
            text = stringResource(R.string.phone_signin_tv_need_account_title),
            fontWeight = FontWeight.Bold,
            fontSize = 17.sp,
            textAlign = TextAlign.Center,
            color = c.onSurface,
        )
        Text(
            text = stringResource(
                if (isGuest) R.string.people_guest_google else R.string.phone_signin_tv_need_account_body,
            ),
            color = c.onSurfaceVariant,
            fontSize = 13.5.sp,
            lineHeight = 19.sp,
            textAlign = TextAlign.Center,
        )
        if (!isGuest) {
            Spacer(Modifier.height(4.dp))
            PhoneSignInActionButton(
                label = stringResource(R.string.ui_sign_in_with_google),
                icon = Icons.Rounded.AccountCircle,
                primary = true,
                onClick = onOpenSignIn,
                modifier = Modifier.testTag("phone_signin_tv_sign_in_first_button"),
            )
        }
    }
}

@Composable
private fun PhoneSignInTvListStep(
    tvs: List<DiscoveredTv>,
    scanning: Boolean,
    busy: Boolean,
    onSelectTv: (DiscoveredTv) -> Unit,
    onScanQr: () -> Unit,
    onRescan: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = stringResource(R.string.phone_signin_tv_pick_tv),
            color = c.onSurfaceVariant,
            fontWeight = FontWeight.Bold,
            fontSize = 13.sp,
        )

        if (tvs.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(c.surfaceContainer)
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (scanning) {
                    CircularProgressIndicator(strokeWidth = 2.5.dp, modifier = Modifier.size(26.dp))
                    Text(stringResource(R.string.cast_scanning), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                } else {
                    Text(stringResource(R.string.cast_no_tvs_title), fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }
                Text(
                    stringResource(R.string.cast_no_tvs_body),
                    color = c.onSurfaceVariant,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                )
                PhoneSignInActionButton(
                    label = stringResource(R.string.cast_retry),
                    icon = Icons.Rounded.Refresh,
                    primary = false,
                    onClick = onRescan,
                )
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                tvs.forEach { tv ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(c.surfaceContainer)
                            .pressable(enabled = !busy, pressedScale = 0.98f) { onSelectTv(tv) }
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                            .testTag("phone_signin_tv_item_${tv.id}"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.Tv, null, tint = c.primary, modifier = Modifier.size(24.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = tv.name,
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                                color = c.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = tv.host,
                                color = c.onSurfaceVariant,
                                fontSize = 12.sp,
                            )
                        }
                        if (busy) {
                            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                        } else {
                            Icon(Icons.Rounded.ChevronRight, null, tint = c.onSurfaceVariant)
                        }
                    }
                }
            }
        }

        PhoneSignInActionButton(
            label = stringResource(R.string.phone_signin_tv_scan_qr),
            icon = Icons.Rounded.QrCodeScanner,
            primary = false,
            onClick = onScanQr,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("phone_signin_tv_scan_qr_button"),
        )
    }
}

@Composable
private fun PhoneSignInCodeStep(
    tv: DiscoveredTv,
    code: String,
    busy: Boolean,
    onCodeChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onRequestNewCode: () -> Unit,
    onBack: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(c.surfaceContainer)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.phone_signin_tv_code_body, tv.name),
            color = c.onSurface,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(c.surfaceContainerHighest)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            BasicTextField(
                value = code,
                onValueChange = onCodeChange,
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.NumberPassword,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(
                    onDone = {
                        focus.clearFocus(force = true)
                        keyboard?.hide()
                        if (code.length == 4 && !busy) onSubmit()
                    },
                ),
                textStyle = TextStyle(
                    color = c.onSurface,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 12.sp,
                    textAlign = TextAlign.Center,
                ),
                cursorBrush = SolidColor(c.primary),
                decorationBox = { inner ->
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        if (code.isEmpty()) {
                            Text(
                                text = stringResource(R.string.cast_pair_hint),
                                color = c.onSurfaceVariant,
                                fontSize = 15.sp,
                            )
                        }
                        inner()
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("phone_signin_tv_code_input"),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PhoneSignInActionButton(
                label = stringResource(R.string.cast_pair_back),
                icon = null,
                primary = false,
                onClick = onBack,
                modifier = Modifier.weight(1f),
            )
            PhoneSignInActionButton(
                label = stringResource(R.string.phone_signin_tv_send_button),
                icon = null,
                primary = true,
                enabled = code.length == 4 && !busy,
                onClick = {
                    focus.clearFocus(force = true)
                    keyboard?.hide()
                    onSubmit()
                },
                modifier = Modifier
                    .weight(1f)
                    .testTag("phone_signin_tv_submit_button"),
            )
        }
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text(
                text = stringResource(R.string.cast_pair_request_new),
                color = c.primary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(CircleShape)
                    .pressable(enabled = !busy, onClick = onRequestNewCode)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
    }
}

@Composable
private fun PhoneSignInActionButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector?,
    primary: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val c = MaterialTheme.colorScheme
    val bg = when {
        !enabled -> c.surfaceContainerHighest.copy(alpha = 0.55f)
        primary -> c.primary
        else -> c.surfaceContainerHighest
    }
    val fg = when {
        !enabled -> c.onSurfaceVariant.copy(alpha = 0.6f)
        primary -> c.onPrimary
        else -> c.onSurface
    }
    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(CircleShape)
            .background(bg)
            .pressable(enabled = enabled, pressedScale = 0.97f, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = fg, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = label,
            color = fg,
            fontWeight = FontWeight.Bold,
            fontSize = 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
