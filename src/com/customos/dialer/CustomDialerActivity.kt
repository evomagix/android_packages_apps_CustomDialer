/*
 * SPDX-FileCopyrightText: 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.customos.dialer

import android.Manifest
import android.app.role.RoleManager
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.CallLog
import android.provider.ContactsContract
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.automirrored.rounded.CallMade
import androidx.compose.material.icons.automirrored.rounded.CallMissed
import androidx.compose.material.icons.automirrored.rounded.CallReceived
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Dialpad
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Message
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.PhoneInTalk
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SimCard
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Voicemail
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CustomDialerActivity : ComponentActivity() {
    private var initialNumberState = mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        extractTelNumber(intent)?.let { initialNumberState.value = it }

        setContent {
            DialerTheme {
                CustomDialerApp(externalNumber = initialNumberState.value)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractTelNumber(intent)?.let { initialNumberState.value = it }
    }

    private fun extractTelNumber(intent: Intent?): String? {
        val data = intent?.data ?: return null
        if (data.scheme == "tel") return data.schemeSpecificPart
        return null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CustomDialerApp(externalNumber: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val inCallState by CallController.uiState.collectAsState()

    var selectedTab by remember { mutableIntStateOf(if (externalNumber.isNotEmpty()) 0 else 1) }
    var dialInput by remember { mutableStateOf(externalNumber) }
    LaunchedEffect(externalNumber) {
        if (externalNumber.isNotEmpty()) {
            dialInput = externalNumber
            selectedTab = 0
        }
    }

    var hasPerms by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED,
        )
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        hasPerms = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
    }

    val roleManager = remember { context.getSystemService(RoleManager::class.java) }
    var isDefaultDialer by remember {
        mutableStateOf(roleManager?.isRoleHeld(RoleManager.ROLE_DIALER) ?: true)
    }
    val roleLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        isDefaultDialer = roleManager?.isRoleHeld(RoleManager.ROLE_DIALER) ?: true
    }

    var recents by remember { mutableStateOf<List<RecentCallItem>>(emptyList()) }
    var contacts by remember { mutableStateOf<List<DialerContact>>(emptyList()) }
    var simAccounts by remember { mutableStateOf<List<SimAccountInfo>>(emptyList()) }
    var selectedSimIndex by remember { mutableIntStateOf(0) }

    fun reloadRecents() {
        if (!hasPerms) return
        scope.launch {
            recents = withContext(Dispatchers.IO) { DialerRepository.loadRecents(context) }
        }
    }

    fun reloadAll() {
        if (!hasPerms) return
        scope.launch {
            recents = withContext(Dispatchers.IO) { DialerRepository.loadRecents(context) }
            contacts = withContext(Dispatchers.IO) { DialerRepository.loadContacts(context) }
            simAccounts = withContext(Dispatchers.IO) { DialerRepository.listSimAccounts(context) }
        }
    }

    LaunchedEffect(hasPerms) { reloadAll() }

    DisposableEffect(context, hasPerms) {
        if (!hasPerms) {
            onDispose { }
        } else {
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    reloadRecents()
                }
            }
            runCatching {
                context.contentResolver.registerContentObserver(
                    CallLog.Calls.CONTENT_URI,
                    true,
                    observer,
                )
            }
            onDispose {
                runCatching { context.contentResolver.unregisterContentObserver(observer) }
            }
        }
    }

    val activeSimHandle = simAccounts.getOrNull(selectedSimIndex)?.handle

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text(stringResource(R.string.app_name), fontWeight = FontWeight.Bold) },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Rounded.Dialpad, null) },
                    label = { Text(stringResource(R.string.tab_keypad)) },
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = {
                        selectedTab = 1
                        reloadAll()
                    },
                    icon = { Icon(Icons.Rounded.History, null) },
                    label = { Text(stringResource(R.string.tab_recents)) },
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = {
                        selectedTab = 2
                        reloadAll()
                    },
                    icon = { Icon(Icons.Rounded.Star, null) },
                    label = { Text(stringResource(R.string.tab_favorites)) },
                )
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            // Active call return banner
            if (inCallState.primaryCall != null) {
                Surface(
                    onClick = {
                        context.startActivity(
                            Intent(context, InCallActivity::class.java).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            },
                        )
                    },
                    color = Color(0xFF1B5E20),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.PhoneInTalk, null, tint = Color.White)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "${inCallState.primaryCall!!.displayName} · ${stringResource(R.string.return_to_call)}",
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            if (!isDefaultDialer && roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_DIALER)) {
                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.set_default_banner),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = {
                                roleLauncher.launch(roleManager.createRequestRoleIntent(RoleManager.ROLE_DIALER))
                            },
                        ) { Text(stringResource(R.string.set_default_btn)) }
                    }
                }
            }

            if (!hasPerms) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(28.dp),
                    ) {
                        Icon(Icons.Rounded.Call, null, modifier = Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.height(12.dp))
                        Text(stringResource(R.string.permission_needed), fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(12.dp))
                        Button(
                            onClick = {
                                permLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.CALL_PHONE,
                                        Manifest.permission.READ_CALL_LOG,
                                        Manifest.permission.WRITE_CALL_LOG,
                                        Manifest.permission.READ_CONTACTS,
                                        Manifest.permission.READ_PHONE_STATE,
                                        Manifest.permission.BLUETOOTH_CONNECT,
                                        Manifest.permission.POST_NOTIFICATIONS,
                                    ),
                                )
                            },
                        ) { Text(stringResource(R.string.grant_permission)) }
                    }
                }
            } else {
                // Dual-SIM selector when 2+ SIMs present
                if (simAccounts.size > 1) {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(bottom = 6.dp),
                    ) {
                        items(simAccounts.indices.toList()) { idx ->
                            FilterChip(
                                selected = selectedSimIndex == idx,
                                onClick = { selectedSimIndex = idx },
                                leadingIcon = { Icon(Icons.Rounded.SimCard, null, modifier = Modifier.size(16.dp)) },
                                label = { Text(simAccounts[idx].label) },
                            )
                        }
                    }
                }

                when (selectedTab) {
                    0 -> KeypadT9Screen(
                        input = dialInput,
                        onInputChange = { dialInput = it },
                        contacts = contacts,
                        onCall = { num -> DialerRepository.placeCall(context, num, activeSimHandle) },
                        onCallVoicemail = { DialerRepository.callVoicemail(context, activeSimHandle) },
                    )
                    1 -> RecentsScreen(
                        recents = recents,
                        onCall = { num -> DialerRepository.placeCall(context, num, activeSimHandle) },
                        onRefresh = { reloadRecents() },
                    )
                    else -> FavoritesAndContactsScreen(
                        contacts = contacts,
                        onCall = { num -> DialerRepository.placeCall(context, num, activeSimHandle) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun KeypadT9Screen(
    input: String,
    onInputChange: (String) -> Unit,
    contacts: List<DialerContact>,
    onCall: (String) -> Unit,
    onCallVoicemail: () -> Unit,
) {
    val context = LocalContext.current
    val toneGen = remember { runCatching { ToneGenerator(AudioManager.STREAM_DTMF, 65) }.getOrNull() }
    DisposableEffect(Unit) { onDispose { runCatching { toneGen?.release() } } }

    fun pasteFromClipboard() {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return
        val clipText = cm.primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
        val sanitized = clipText.filter { it.isDigit() || it in "+*#,-; " }.trim()
        if (sanitized.isNotEmpty()) {
            onInputChange(input + sanitized)
        }
    }

    val digitsOnly = remember(input) { input.filter { it.isDigit() } }
    val t9Matches = remember(digitsOnly, contacts) {
        if (digitsOnly.isEmpty()) emptyList()
        else contacts.filter {
            it.cleanNumber.contains(digitsOnly) || it.t9Name.contains(digitsOnly)
        }.take(6)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        // T9 live suggestions
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(vertical = 4.dp),
        ) {
            if (input.isNotEmpty() && t9Matches.isEmpty()) {
                item {
                    Card(
                        onClick = {
                            val addIntent = Intent(Intent.ACTION_INSERT).apply {
                                type = ContactsContract.Contacts.CONTENT_TYPE
                                putExtra(ContactsContract.Intents.Insert.PHONE, input)
                            }
                            runCatching { context.startActivity(addIntent) }
                        },
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Rounded.PersonAdd, null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(12.dp))
                            Text("${stringResource(R.string.add_contact)} ($input)", fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
            items(t9Matches, key = { "${it.contactId}_${it.number}" }) { match ->
                Card(
                    onClick = { onCall(match.number) },
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(match.name.ifBlank { match.number }, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            Text(match.number, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Icon(Icons.Rounded.Call, null, tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }

        // Number display bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .combinedClickable(
                        onClick = {},
                        onLongClick = { pasteFromClipboard() },
                    )
                    .padding(vertical = 4.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = input,
                    fontSize = 32.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = { pasteFromClipboard() }) {
                Icon(
                    Icons.Rounded.ContentPaste,
                    contentDescription = stringResource(R.string.action_paste),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (input.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .combinedClickable(
                            onClick = { onInputChange(input.dropLast(1)) },
                            onLongClick = { onInputChange("") },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.AutoMirrored.Rounded.Backspace, contentDescription = null)
                }
            }
        }

        // Dialpad grid
        val pad = listOf(
            listOf("1" to "", "2" to "ABC", "3" to "DEF"),
            listOf("4" to "GHI", "5" to "JKL", "6" to "MNO"),
            listOf("7" to "PQRS", "8" to "TUV", "9" to "WXYZ"),
            listOf("*" to "", "0" to "+", "#" to ""),
        )
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            pad.forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    row.forEach { (digit, sub) ->
                        Surface(
                            shape = RoundedCornerShape(24.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier
                                .width(98.dp)
                                .height(62.dp)
                                .clip(RoundedCornerShape(24.dp))
                                .combinedClickable(
                                    onClick = {
                                        onInputChange(input + digit)
                                        playKeypadTone(toneGen, digit[0])
                                    },
                                    onLongClick = {
                                        when (digit) {
                                            "0" -> onInputChange(input + "+")
                                            "1" -> onCallVoicemail()
                                        }
                                    },
                                ),
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Text(digit, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                                if (digit == "1") {
                                    Icon(
                                        Icons.Rounded.Voicemail,
                                        contentDescription = stringResource(R.string.action_voicemail),
                                        modifier = Modifier.size(14.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                } else if (sub.isNotEmpty()) {
                                    Text(
                                        sub,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            FilledIconButton(
                onClick = { if (input.isNotBlank()) onCall(input) },
                enabled = input.isNotBlank(),
                modifier = Modifier.size(68.dp),
                shape = CircleShape,
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = Color(0xFF2E7D32),
                    contentColor = Color.White,
                ),
            ) {
                Icon(Icons.Rounded.Call, contentDescription = null, modifier = Modifier.size(30.dp))
            }
        }
    }
}

private data class GroupedRecentCall(
    val latest: RecentCallItem,
    val ids: List<Long>,
    val count: Int,
)

private fun normalizePhoneNumber(number: String): String =
    number.filter { it.isDigit() || it == '+' }

private fun groupConsecutiveRecents(items: List<RecentCallItem>): List<GroupedRecentCall> {
    val result = mutableListOf<GroupedRecentCall>()
    for (item in items) {
        val curNorm = normalizePhoneNumber(item.number)
        val last = result.lastOrNull()
        val prevNorm = last?.let { normalizePhoneNumber(it.latest.number) }.orEmpty()
        if (last != null && curNorm.isNotEmpty() && curNorm == prevNorm && last.latest.type == item.type) {
            result[result.lastIndex] = last.copy(
                ids = last.ids + item.id,
                count = last.count + 1,
            )
        } else {
            result.add(GroupedRecentCall(latest = item, ids = listOf(item.id), count = 1))
        }
    }
    return result
}

@Composable
private fun ContactAvatar(
    photoUri: String?,
    modifier: Modifier = Modifier,
    fallback: @Composable () -> Unit,
) {
    val context = LocalContext.current
    var bitmap by remember(photoUri) {
        mutableStateOf(photoUri?.let { ContactPhotoCache.get(it) })
    }
    LaunchedEffect(photoUri) {
        if (photoUri != null && bitmap == null) {
            bitmap = ContactPhotoCache.load(context, photoUri)
        }
    }
    val bmp = bitmap
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier.clip(CircleShape),
        )
    } else {
        fallback()
    }
}

@Composable
private fun RecentsScreen(
    recents: List<RecentCallItem>,
    onCall: (String) -> Unit,
    onRefresh: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var filterMissed by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var expandedId by remember { mutableStateOf<Long?>(null) }

    val grouped = remember(recents, filterMissed, query) {
        val byType = if (!filterMissed) recents
        else recents.filter { it.type == CallLog.Calls.MISSED_TYPE || it.type == CallLog.Calls.REJECTED_TYPE }
        val groups = groupConsecutiveRecents(byType)
        if (query.isBlank()) {
            groups
        } else {
            val qDigits = query.filter { it.isDigit() }
            groups.filter { g ->
                val item = g.latest
                item.displayName.contains(query, ignoreCase = true) ||
                    item.number.contains(query, ignoreCase = true) ||
                    (qDigits.isNotEmpty() && normalizePhoneNumber(item.number).contains(qDigits))
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text(stringResource(R.string.search_recents)) },
            leadingIcon = { Icon(Icons.Rounded.Search, null) },
            trailingIcon = if (query.isNotEmpty()) {
                {
                    IconButton(onClick = { query = "" }) {
                        Icon(Icons.Rounded.Close, contentDescription = null)
                    }
                }
            } else {
                null
            },
            singleLine = true,
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp),
        )

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(bottom = 8.dp),
        ) {
            FilterChip(
                selected = !filterMissed,
                onClick = { filterMissed = false },
                label = { Text(stringResource(R.string.filter_all)) },
            )
            FilterChip(
                selected = filterMissed,
                onClick = { filterMissed = true },
                label = { Text(stringResource(R.string.filter_missed)) },
            )
        }

        if (grouped.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.no_recents), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(grouped, key = { it.latest.id }) { group ->
                    val item = group.latest
                    val expanded = expandedId == item.id
                    val isMissed = item.type == CallLog.Calls.MISSED_TYPE || item.type == CallLog.Calls.REJECTED_TYPE
                    Card(
                        onClick = { expandedId = if (expanded) null else item.id },
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val icon = when (item.type) {
                                    CallLog.Calls.OUTGOING_TYPE -> Icons.AutoMirrored.Rounded.CallMade
                                    CallLog.Calls.MISSED_TYPE, CallLog.Calls.REJECTED_TYPE -> Icons.AutoMirrored.Rounded.CallMissed
                                    else -> Icons.AutoMirrored.Rounded.CallReceived
                                }
                                ContactAvatar(
                                    photoUri = item.photoUri,
                                    modifier = Modifier.size(42.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(42.dp)
                                            .clip(CircleShape)
                                            .background(
                                                if (isMissed) MaterialTheme.colorScheme.errorContainer
                                                else MaterialTheme.colorScheme.primaryContainer,
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            icon,
                                            contentDescription = null,
                                            tint = if (isMissed) MaterialTheme.colorScheme.onErrorContainer
                                            else MaterialTheme.colorScheme.onPrimaryContainer,
                                        )
                                    }
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    val baseTitle = item.displayName.ifBlank {
                                        item.number.ifBlank { stringResource(R.string.unknown_caller) }
                                    }
                                    val title = if (group.count > 1) "$baseTitle (${group.count})" else baseTitle
                                    Text(
                                        text = title,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (isMissed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val dateStr = SimpleDateFormat("dd MMM · HH:mm", Locale.getDefault()).format(Date(item.dateMillis))
                                    val durStr = if (item.durationSec > 0) " · ${item.durationSec}s" else ""
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (!item.photoUri.isNullOrBlank()) {
                                            Icon(
                                                icon,
                                                contentDescription = null,
                                                modifier = Modifier.size(14.dp),
                                                tint = if (isMissed) MaterialTheme.colorScheme.error
                                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            Spacer(Modifier.width(4.dp))
                                        }
                                        Text(
                                            text = "${item.number} · $dateStr$durStr",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                FilledTonalIconButton(
                                    onClick = { if (item.number.isNotBlank()) onCall(item.number) },
                                ) {
                                    Icon(Icons.Rounded.Call, contentDescription = null)
                                }
                            }

                            if (expanded && item.number.isNotBlank()) {
                                val blocked = remember(item.number) { DialerRepository.isBlocked(context, item.number) }
                                Spacer(Modifier.height(10.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceEvenly,
                                ) {
                                    TextButton(
                                        onClick = {
                                            context.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${item.number}")))
                                        },
                                    ) {
                                        Icon(Icons.Rounded.Message, null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(stringResource(R.string.send_sms))
                                    }
                                    if (item.displayName.isBlank()) {
                                        TextButton(
                                            onClick = {
                                                val addIntent = Intent(Intent.ACTION_INSERT).apply {
                                                    type = ContactsContract.Contacts.CONTENT_TYPE
                                                    putExtra(ContactsContract.Intents.Insert.PHONE, item.number)
                                                }
                                                runCatching { context.startActivity(addIntent) }
                                            },
                                        ) {
                                            Icon(Icons.Rounded.PersonAdd, null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text(stringResource(R.string.add_contact))
                                        }
                                    }
                                    TextButton(
                                        onClick = {
                                            scope.launch {
                                                withContext(Dispatchers.IO) {
                                                    DialerRepository.toggleBlockNumber(context, item.number)
                                                }
                                                expandedId = null
                                            }
                                        },
                                    ) {
                                        Icon(Icons.Rounded.Block, null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(stringResource(if (blocked) R.string.unblock_number else R.string.block_number))
                                    }
                                    IconButton(
                                        onClick = {
                                            scope.launch {
                                                withContext(Dispatchers.IO) {
                                                    DialerRepository.deleteRecents(context, group.ids)
                                                }
                                                onRefresh()
                                            }
                                        },
                                    ) {
                                        Icon(Icons.Rounded.Delete, contentDescription = stringResource(R.string.delete_entry))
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

@Composable
private fun FavoritesAndContactsScreen(
    contacts: List<DialerContact>,
    onCall: (String) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(contacts, query) {
        if (query.isBlank()) contacts
        else contacts.filter {
            it.name.contains(query, true) || it.number.contains(query, true)
        }
    }
    val favs = remember(filtered) { filtered.filter { it.starred } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text(stringResource(R.string.search_phone)) },
            leadingIcon = { Icon(Icons.Rounded.Search, null) },
            singleLine = true,
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 10.dp),
        )

        if (filtered.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.no_favorites), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (favs.isNotEmpty()) {
                    item {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(bottom = 8.dp),
                        ) {
                            items(favs, key = { "fav_${it.contactId}_${it.number}" }) { fav ->
                                Card(
                                    onClick = { onCall(fav.number) },
                                    shape = RoundedCornerShape(22.dp),
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                                    modifier = Modifier.width(124.dp),
                                ) {
                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        ContactAvatar(
                                            photoUri = fav.photoUri,
                                            modifier = Modifier.size(44.dp),
                                        ) {
                                            Surface(
                                                shape = CircleShape,
                                                color = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(44.dp),
                                            ) {
                                                Box(contentAlignment = Alignment.Center) {
                                                    Text(
                                                        fav.name.firstOrNull()?.uppercaseChar()?.toString() ?: "?",
                                                        color = MaterialTheme.colorScheme.onPrimary,
                                                        fontWeight = FontWeight.Bold,
                                                    )
                                                }
                                            }
                                        }
                                        Spacer(Modifier.height(8.dp))
                                        Text(
                                            fav.name.ifBlank { fav.number },
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                items(filtered, key = { "${it.contactId}_${it.number}" }) { c ->
                    Card(
                        onClick = { onCall(c.number) },
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ContactAvatar(
                                photoUri = c.photoUri,
                                modifier = Modifier.size(40.dp),
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    modifier = Modifier.size(40.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            c.name.firstOrNull()?.uppercaseChar()?.toString() ?: "?",
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            fontWeight = FontWeight.Bold,
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(c.name.ifBlank { c.number }, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                Text(c.number, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            FilledTonalIconButton(onClick = { onCall(c.number) }) {
                                Icon(Icons.Rounded.Call, contentDescription = null)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun playKeypadTone(gen: ToneGenerator?, digit: Char) {
    if (gen == null) return
    val tone = when (digit) {
        '0' -> ToneGenerator.TONE_DTMF_0
        '1' -> ToneGenerator.TONE_DTMF_1
        '2' -> ToneGenerator.TONE_DTMF_2
        '3' -> ToneGenerator.TONE_DTMF_3
        '4' -> ToneGenerator.TONE_DTMF_4
        '5' -> ToneGenerator.TONE_DTMF_5
        '6' -> ToneGenerator.TONE_DTMF_6
        '7' -> ToneGenerator.TONE_DTMF_7
        '8' -> ToneGenerator.TONE_DTMF_8
        '9' -> ToneGenerator.TONE_DTMF_9
        '*' -> ToneGenerator.TONE_DTMF_S
        '#' -> ToneGenerator.TONE_DTMF_P
        else -> return
    }
    runCatching { gen.startTone(tone, 90) }
}
