package com.simaigateway.companion.dialer

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Contact details screen (FR-40, FR-41, FR-42):
 * displays contact photo, all phone numbers, favourite toggle, Edit, Share, Delete, and Call.
 */
@Composable
fun ContactDetailsScreen(
    contact: GroupedContact,
    onBack: () -> Unit,
) {
    val ctx = LocalContext.current
    val c = LocalDialerColors.current
    val scope = rememberCoroutineScope()
    val grouped by DialerRepo.groupedContacts.collectAsState()
    val current = grouped.firstOrNull { it.contactId == contact.contactId } ?: contact

    var isStarred by remember(current.contactId, current.isStarred) { mutableStateOf(current.isStarred) }
    var confirmDelete by remember { mutableStateOf(false) }

    val contactUri = remember(current.contactId, current.lookupKey) {
        if (!current.lookupKey.isNullOrBlank()) {
            ContactsContract.Contacts.getLookupUri(current.contactId, current.lookupKey)
        } else {
            Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_URI, current.contactId.toString())
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete contact") },
            text = { Text("Delete ${current.name.ifBlank { current.primaryNumber }} from your contacts?") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    scope.launch {
                        val deleted = withContext(Dispatchers.IO) { deleteContact(ctx, contactUri) }
                        if (deleted) {
                            DialerRepo.refresh()
                            onBack()
                        } else {
                            Toast.makeText(ctx, "Unable to delete contact (permission or read-only account)", Toast.LENGTH_SHORT).show()
                        }
                    }
                }) { Text("Delete", color = c.red) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("Cancel") }
            }
        )
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(c.bg)
            .statusBarsPadding()
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(56.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = c.text)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = {
                    val next = !isStarred
                    isStarred = next
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) { setContactStarred(ctx, current.contactId, next) }
                        if (ok) DialerRepo.refresh()
                        else {
                            isStarred = !next
                            Toast.makeText(ctx, "Could not update favourite", Toast.LENGTH_SHORT).show()
                        }
                    }
                }) {
                    Icon(
                        if (isStarred) Icons.Filled.Star else Icons.Outlined.StarBorder,
                        "Toggle favourite",
                        tint = if (isStarred) c.accent else c.text
                    )
                }
                IconButton(onClick = {
                    val editIntent = Intent(Intent.ACTION_EDIT).apply {
                        setDataAndType(contactUri, ContactsContract.Contacts.CONTENT_ITEM_TYPE)
                        putExtra("finishActivityOnSaveCompleted", true)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    try {
                        ctx.startActivity(editIntent)
                    } catch (_: Throwable) {
                        Toast.makeText(ctx, "No contacts editor available", Toast.LENGTH_SHORT).show()
                    }
                }) {
                    Icon(Icons.Filled.Edit, "Edit contact", tint = c.text)
                }
                IconButton(onClick = { shareContact(ctx, current) }) {
                    Icon(Icons.Filled.Share, "Share contact", tint = c.text)
                }
                IconButton(onClick = { confirmDelete = true }) {
                    Icon(Icons.Filled.Delete, "Delete contact", tint = c.red)
                }
            }
        }

        LazyColumn(Modifier.fillMaxSize()) {
            item {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 20.dp, horizontal = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Avatar(
                        name = current.name.ifBlank { current.primaryNumber },
                        size = 84,
                        photoUri = current.photoUri
                    )
                    Spacer(Modifier.height(14.dp))
                    Text(
                        current.name.ifBlank { current.primaryNumber },
                        fontSize = 24.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = c.text,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            item { SectionLabel("Phone numbers") }

            items(current.numbers.size) { idx ->
                val num = current.numbers[idx]
                CardRow(
                    index = idx,
                    count = current.numbers.size,
                    modifier = Modifier.clickable { DialerData.placeCall(ctx, num, null) },
                    dividerInset = 24
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(num, fontSize = 17.sp, color = c.text)
                            Text("Mobile / Phone", fontSize = 13.sp, color = c.subtext)
                        }
                        Box(
                            Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(c.green.copy(alpha = 0.14f))
                                .clickable { DialerData.placeCall(ctx, num, null) },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Filled.Call, "Call $num", tint = c.green, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(28.dp)) }
        }
    }
}

private fun setContactStarred(ctx: Context, contactId: Long, starred: Boolean): Boolean {
    if (ctx.checkSelfPermission(Manifest.permission.WRITE_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
        return false
    }
    return try {
        val values = ContentValues().apply {
            put(ContactsContract.Contacts.STARRED, if (starred) 1 else 0)
        }
        val rows = ctx.contentResolver.update(
            ContactsContract.Contacts.CONTENT_URI,
            values,
            "${ContactsContract.Contacts._ID} = ?",
            arrayOf(contactId.toString())
        )
        rows > 0
    } catch (_: Throwable) {
        false
    }
}

private fun deleteContact(ctx: Context, contactUri: Uri): Boolean {
    if (ctx.checkSelfPermission(Manifest.permission.WRITE_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
        return false
    }
    return try {
        ctx.contentResolver.delete(contactUri, null, null) > 0
    } catch (_: Throwable) {
        false
    }
}

private fun shareContact(ctx: Context, contact: GroupedContact) {
    val vcardUri = if (!contact.lookupKey.isNullOrBlank()) {
        Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_VCARD_URI, contact.lookupKey)
    } else null

    if (vcardUri != null) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = ContactsContract.Contacts.CONTENT_VCARD_TYPE
            putExtra(Intent.EXTRA_STREAM, vcardUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            ctx.startActivity(Intent.createChooser(intent, "Share contact").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        } catch (_: Throwable) { }
    }

    val text = buildString {
        if (contact.name.isNotBlank()) appendLine(contact.name)
        contact.numbers.forEach { appendLine(it) }
    }.trim()
    val fallback = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    ctx.startActivity(Intent.createChooser(fallback, "Share contact").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
