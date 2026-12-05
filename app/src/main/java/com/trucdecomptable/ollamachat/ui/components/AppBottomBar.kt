package com.trucdecomptable.ollamachat.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.trucdecomptable.ollamachat.R

/** Bottom tabs: written conversations, and the spoken phone mode. */
@Composable
fun AppBottomBar(
    current: String,
    onOpenConversations: () -> Unit,
    onOpenPhone: () -> Unit,
) {
    NavigationBar {
        NavigationBarItem(
            selected = current == "conversations",
            onClick = onOpenConversations,
            icon = { Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = null) },
            label = { Text(stringResource(R.string.tab_conversations)) },
        )
        NavigationBarItem(
            selected = current == "phone",
            onClick = onOpenPhone,
            icon = { Icon(Icons.Filled.Phone, contentDescription = null) },
            label = { Text(stringResource(R.string.tab_phone)) },
        )
    }
}
