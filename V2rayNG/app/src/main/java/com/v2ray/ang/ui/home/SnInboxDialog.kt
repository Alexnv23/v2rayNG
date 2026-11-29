package com.v2ray.ang.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.v2ray.ang.R
import com.v2ray.ang.handler.SnInbox
import com.v2ray.ang.ui.compose.SnCardBg
import com.v2ray.ang.ui.compose.SnGold

@Composable
internal fun SnInboxButton(hasUnread: Boolean, onOpen: () -> Unit) {
    val status = stringResource(R.string.sn_news_unread)
    IconButton(
        onClick = onOpen,
        modifier = Modifier.size(48.dp).semantics { if (hasUnread) stateDescription = status },
    ) {
        Box(Modifier.size(42.dp).background(SnCardBg, CircleShape), contentAlignment = Alignment.Center) {
            Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_sn_envelope), stringResource(R.string.sn_news_title), tint = SnGold)
                if (hasUnread) {
                    Box(Modifier.align(Alignment.TopEnd).size(10.dp).background(SnCardBg, CircleShape).padding(1.5.dp).background(SnGold, CircleShape))
                }
            }
        }
    }
}

@Composable
internal fun SnInboxDialog(inbox: SnInbox, onRead: (String) -> Unit, onClose: () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.sn_news_title)) },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                items(inbox.items, key = { it.id }) { item ->
                    val unread = item.id !in inbox.readIds
                    val status = stringResource(R.string.sn_news_unread)
                    Column(
                        Modifier.fillMaxWidth().clickable {
                            if (expanded == item.id) expanded = null
                            else {
                                expanded = item.id
                                onRead(item.id)
                            }
                        }.semantics { if (unread) stateDescription = status }
                            .heightIn(min = 48.dp).padding(vertical = 12.dp),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (unread) {
                                Box(Modifier.size(8.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
                                Spacer(Modifier.width(8.dp))
                            }
                            Text(item.title, fontWeight = if (unread) FontWeight.Bold else FontWeight.Normal)
                        }
                        if (expanded == item.id) {
                            Spacer(Modifier.height(7.dp))
                            Text(item.text, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    HorizontalDivider()
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.action_close)) } },
    )
}
