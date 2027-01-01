/*
 * SPDX-FileCopyrightText: 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.customos.dialer

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.BlockedNumberContract
import android.provider.CallLog
import android.provider.ContactsContract
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Collections

data class RecentCallItem(
    val id: Long,
    val number: String,
    val displayName: String,
    val type: Int,
    val dateMillis: Long,
    val durationSec: Long,
    val photoUri: String?,
)

data class DialerContact(
    val contactId: Long,
    val name: String,
    val number: String,
    val starred: Boolean,
    val photoUri: String?,
    val t9Name: String,
    val cleanNumber: String,
)

data class SimAccountInfo(
    val handle: PhoneAccountHandle,
    val label: String,
)

object DialerRepository {

    fun toT9(text: String): String = buildString(text.length) {
        for (ch in text.lowercase()) {
            when (ch) {
                in '0'..'9' -> append(ch)
                'a', 'b', 'c', 'á', 'à', 'ä', 'â' -> append('2')
                'd', 'e', 'f', 'é', 'è', 'ë', 'ê' -> append('3')
                'g', 'h', 'i', 'í', 'ì', 'ï', 'î' -> append('4')
                'j', 'k', 'l' -> append('5')
                'm', 'n', 'o', 'ñ', 'ó', 'ò', 'ö', 'ô' -> append('6')
                'p', 'q', 'r', 's' -> append('7')
                't', 'u', 'v', 'ú', 'ù', 'ü', 'û' -> append('8')
                'w', 'x', 'y', 'z' -> append('9')
            }
        }
    }

    fun lookupCallerInfo(context: Context, number: String): Pair<String?, String?> {
        if (number.isBlank()) return null to null
        return runCatching {
            val uri = Uri.withAppendedPath(
                ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                Uri.encode(number),
            )
            context.contentResolver.query(
                uri,
                arrayOf(
                    ContactsContract.PhoneLookup.DISPLAY_NAME,
                    ContactsContract.PhoneLookup.PHOTO_URI,
                ),
                null,
                null,
                null,
            )?.use { c ->
                if (c.moveToFirst()) c.getString(0) to c.getString(1) else null to null
            } ?: (null to null)
        }.getOrDefault(null to null)
    }

    fun loadRecents(context: Context, limit: Int = 120): List<RecentCallItem> {
        val list = mutableListOf<RecentCallItem>()
        runCatching {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(
                    CallLog.Calls._ID,
                    CallLog.Calls.NUMBER,
                    CallLog.Calls.CACHED_NAME,
                    CallLog.Calls.TYPE,
                    CallLog.Calls.DATE,
                    CallLog.Calls.DURATION,
                    CallLog.Calls.CACHED_PHOTO_URI,
                ),
                null,
                null,
                "${CallLog.Calls.DATE} DESC",
            )?.use { c ->
                var count = 0
                while (c.moveToNext() && count < limit) {
                    count++
                    list.add(
                        RecentCallItem(
                            id = c.getLong(0),
                            number = c.getString(1).orEmpty(),
                            displayName = c.getString(2).orEmpty(),
                            type = c.getInt(3),
                            dateMillis = c.getLong(4),
                            durationSec = c.getLong(5),
                            photoUri = c.getString(6),
                        ),
                    )
                }
            }
        }
        return list
    }

    fun deleteRecent(context: Context, callId: Long) {
        runCatching {
            context.contentResolver.delete(
                CallLog.Calls.CONTENT_URI,
                "${CallLog.Calls._ID} = ?",
                arrayOf(callId.toString()),
            )
        }
    }

    fun deleteRecents(context: Context, callIds: List<Long>) {
        callIds.forEach { deleteRecent(context, it) }
    }

    fun loadContacts(context: Context): List<DialerContact> {
        val list = mutableListOf<DialerContact>()
        val seen = HashSet<String>()
        runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY,
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ContactsContract.CommonDataKinds.Phone.STARRED,
                    ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI,
                ),
                null,
                null,
                "${ContactsContract.CommonDataKinds.Phone.STARRED} DESC, ${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY} COLLATE NOCASE ASC",
            )?.use { c ->
                while (c.moveToNext()) {
                    val cid = c.getLong(0)
                    val name = c.getString(1)?.trim().orEmpty()
                    val num = c.getString(2)?.trim().orEmpty()
                    if (num.isEmpty()) continue
                    val clean = num.filter { it.isDigit() || it == '+' }
                    val dedupKey = "$cid:$clean"
                    if (!seen.add(dedupKey)) continue
                    list.add(
                        DialerContact(
                            contactId = cid,
                            name = name,
                            number = num,
                            starred = c.getInt(3) == 1,
                            photoUri = c.getString(4),
                            t9Name = toT9(name),
                            cleanNumber = clean.filter { it.isDigit() },
                        ),
                    )
                }
            }
        }
        return list
    }

    fun listSimAccounts(context: Context): List<SimAccountInfo> {
        return runCatching {
            val tm = context.getSystemService(TelecomManager::class.java) ?: return emptyList()
            tm.callCapablePhoneAccounts.mapIndexed { idx, handle ->
                val acc = tm.getPhoneAccount(handle)
                val label = acc?.label?.toString()?.takeIf { it.isNotBlank() } ?: "SIM ${idx + 1}"
                SimAccountInfo(handle = handle, label = label)
            }
        }.getOrDefault(emptyList())
    }

    fun placeCall(context: Context, rawNumber: String, simHandle: PhoneAccountHandle? = null) {
        val number = rawNumber.trim()
        if (number.isEmpty()) return
        val telMgr = context.getSystemService(TelephonyManager::class.java)
        val isEmergency = runCatching { telMgr?.isEmergencyNumber(number) == true }.getOrDefault(false)
        val uri = Uri.fromParts("tel", number, null)

        if (isEmergency) {
            // Delegate emergency numbers safely via privileged Telecom call intent
            val intent = Intent(Intent.ACTION_CALL_EMERGENCY, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(intent) }.onFailure {
                val tm = context.getSystemService(TelecomManager::class.java)
                runCatching { tm?.placeCall(uri, Bundle()) }
            }
            return
        }

        val tm = context.getSystemService(TelecomManager::class.java)
        val extras = Bundle().apply {
            if (simHandle != null) {
                putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, simHandle)
            }
        }
        runCatching {
            tm?.placeCall(uri, extras)
        }.onFailure {
            val fallback = Intent(Intent.ACTION_CALL, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(fallback) }
        }
    }

    fun callVoicemail(context: Context, simHandle: PhoneAccountHandle? = null) {
        val tm = context.getSystemService(TelecomManager::class.java)
        val handle = simHandle
            ?: runCatching { tm?.getDefaultOutgoingPhoneAccount(PhoneAccount.SCHEME_VOICEMAIL) }.getOrNull()
            ?: runCatching { tm?.getDefaultOutgoingPhoneAccount(PhoneAccount.SCHEME_TEL) }.getOrNull()
        val vmNumber = runCatching {
            if (handle != null) tm?.getVoiceMailNumber(handle) else null
        }.getOrNull()
        if (!vmNumber.isNullOrBlank()) {
            placeCall(context, vmNumber, simHandle)
            return
        }
        val vmUri = Uri.fromParts(PhoneAccount.SCHEME_VOICEMAIL, "", null)
        val extras = Bundle().apply {
            if (simHandle != null) {
                putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, simHandle)
            }
        }
        runCatching {
            tm?.placeCall(vmUri, extras)
        }.onFailure {
            val fallback = Intent(Intent.ACTION_CALL, vmUri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(fallback) }
        }
    }

    fun isBlocked(context: Context, number: String): Boolean {
        if (number.isBlank()) return false
        return runCatching { BlockedNumberContract.isBlocked(context, number) }.getOrDefault(false)
    }

    fun toggleBlockNumber(context: Context, number: String): Boolean {
        if (number.isBlank()) return false
        return runCatching {
            if (BlockedNumberContract.isBlocked(context, number)) {
                BlockedNumberContract.unblock(context, number)
                false
            } else {
                val values = ContentValues().apply {
                    put(BlockedNumberContract.BlockedNumbers.COLUMN_ORIGINAL_NUMBER, number)
                }
                context.contentResolver.insert(BlockedNumberContract.BlockedNumbers.CONTENT_URI, values)
                true
            }
        }.getOrDefault(false)
    }
}

object ContactPhotoCache {
    private val cache = object : LruCache<String, Bitmap>(4 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }
    private val failedUris = Collections.synchronizedSet(HashSet<String>())

    fun get(uri: String): Bitmap? = cache.get(uri)

    suspend fun load(context: Context, uri: String): Bitmap? {
        cache.get(uri)?.let { return it }
        if (failedUris.contains(uri)) return null
        return withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.openInputStream(Uri.parse(uri))?.use { stream ->
                    BitmapFactory.decodeStream(stream)
                }
            }.getOrNull()?.also { bmp ->
                cache.put(uri, bmp)
            } ?: run {
                failedUris.add(uri)
                null
            }
        }
    }
}
