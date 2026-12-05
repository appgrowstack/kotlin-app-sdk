package com.appgrowstack.notices.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.appgrowstack.notices.AppNotices
import com.appgrowstack.notices.Notice
import com.appgrowstack.notices.NoticeCardStyle
import com.appgrowstack.notices.NoticeDateLabel
import com.appgrowstack.notices.NoticeFormat
import com.appgrowstack.notices.NoticeImage
import com.appgrowstack.notices.NoticeKind
import com.appgrowstack.notices.NoticeLink
import com.appgrowstack.notices.NoticeOpenSource
import com.appgrowstack.notices.NoticeSurface
import kotlinx.coroutines.launch

public typealias NoticeLinkHandler = (NoticeLink) -> Unit

public typealias NoticeImageContent = @Composable (image: NoticeImage, modifier: Modifier) -> Unit

@Composable
internal fun kindLabel(kind: NoticeKind): String = when (kind) {
    NoticeKind.ANNOUNCEMENT -> stringResource(R.string.notices_kind_announcement)
    NoticeKind.FEATURE -> stringResource(R.string.notices_kind_feature)
    NoticeKind.MAINTENANCE -> stringResource(R.string.notices_kind_maintenance)
    NoticeKind.SUPPORT_REPLY -> stringResource(R.string.notices_kind_support_reply)
}

internal fun kindIcon(kind: NoticeKind): ImageVector = when (kind) {
    NoticeKind.ANNOUNCEMENT -> Icons.Filled.Info
    NoticeKind.FEATURE -> Icons.Filled.Star
    NoticeKind.MAINTENANCE -> Icons.Filled.Build
    NoticeKind.SUPPORT_REPLY -> Icons.Filled.Email
}

@Composable
internal fun dateText(publishedAt: Long): String = when (val label = NoticeFormat.date(publishedAt, System.currentTimeMillis())) {
    is NoticeDateLabel.Time -> label.text
    NoticeDateLabel.Yesterday -> stringResource(R.string.notices_yesterday)
    is NoticeDateLabel.Weekday -> label.text
    is NoticeDateLabel.MonthDay -> label.text
}

@Composable
internal fun openLink(onLink: NoticeLinkHandler?): NoticeLinkHandler {
    val uri = LocalUriHandler.current
    return { link -> if (onLink != null) onLink(link) else if (link is NoticeLink.Url) runCatching { uri.openUri(link.url) } }
}

@Composable
public fun NoticeBadge(count: Int, modifier: Modifier = Modifier) {
    val text = NoticeFormat.badge(count) ?: return
    val t = noticeTheme
    Box(
        modifier
            .heightIn(min = 16.dp, max = 16.dp)
            .defaultMinSize(minWidth = 16.dp)
            .clip(CircleShape)
            .background(t.badge)
            .padding(horizontal = if (text.length > 1) 4.dp else 0.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = t.badgeText, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
public fun NoticeBell(notices: AppNotices, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val state by notices.state.collectAsState()
    val t = noticeTheme
    val label = if (state.unreadCount > 0) {
        stringResource(R.string.notices_bell) + ", " + stringResource(R.string.notices_unread, state.unreadCount)
    } else {
        stringResource(R.string.notices_bell)
    }
    IconButton(onClick = onClick, modifier = modifier.semantics { contentDescription = label }) {
        Box {
            Icon(Icons.Filled.Notifications, contentDescription = null, tint = t.primaryText)
            NoticeBadge(state.unreadCount, Modifier.align(Alignment.TopEnd).offset(x = 6.dp, y = (-4).dp))
        }
    }
}

@Composable
public fun NoticeKindIcon(kind: NoticeKind, modifier: Modifier = Modifier) {
    val t = noticeTheme
    Box(modifier.size(40.dp).clip(CircleShape).background(t.color(kind)), contentAlignment = Alignment.Center) {
        Icon(kindIcon(kind), contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
    }
}

@Composable
public fun NoticeRow(notice: Notice, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val t = noticeTheme
    Row(
        modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        NoticeKindIcon(notice.kind)
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!notice.read) {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(t.unreadDot))
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    notice.title,
                    style = t.body,
                    fontWeight = if (notice.read) FontWeight.Normal else FontWeight.Bold,
                    color = t.primaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(dateText(notice.publishedAt), style = t.caption, color = t.secondaryText, maxLines = 1)
            }
            Text(NoticeFormat.excerpt(notice.body), style = t.caption, color = t.secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
public fun NoticeList(
    notices: AppNotices,
    modifier: Modifier = Modifier,
    onOpen: (Notice) -> Unit,
) {
    val state by notices.state.collectAsState()
    val t = noticeTheme
    val scope = rememberCoroutineScope()
    var confirms by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { notices.refresh() }
    Column(modifier.fillMaxSize().background(t.background)) {
        if (state.unreadCount > 0) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { confirms = true }) { Text(stringResource(R.string.notices_mark_all_read), color = t.accent) }
            }
        }
        if (state.notices.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.notices_empty), style = t.body, color = t.secondaryText)
            }
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(state.notices, key = { it.id }) { notice ->
                    LaunchedEffect(notice.id) { notices.shown(notice, NoticeSurface.LIST) }
                    NoticeRow(notice) {
                        onOpen(notice)
                        scope.launch { notices.open(notice.id, NoticeOpenSource.LIST) }
                    }
                    HorizontalDivider(Modifier.padding(start = 68.dp))
                }
            }
        }
    }
    if (confirms) {
        MarkAllReadSheet(onConfirm = {
            confirms = false
            scope.launch { notices.markAllRead() }
        }, onCancel = { confirms = false })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MarkAllReadSheet(onConfirm: () -> Unit, onCancel: () -> Unit) {
    val t = noticeTheme
    ModalBottomSheet(onDismissRequest = onCancel, containerColor = t.background) {
        Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.notices_mark_all_read), style = t.title, color = t.primaryText)
            Text(stringResource(R.string.notices_mark_all_read_question), style = t.body, color = t.secondaryText, textAlign = TextAlign.Center)
            PrimaryButton(stringResource(R.string.notices_mark_all_read_confirm), onConfirm)
            TextButton(onClick = onCancel) { Text(stringResource(R.string.notices_cancel), color = t.secondaryText) }
        }
    }
}

@Composable
internal fun PrimaryButton(text: String, onClick: () -> Unit) {
    val t = noticeTheme
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
        shape = RoundedCornerShape(t.cornerRadius),
        colors = ButtonDefaults.buttonColors(containerColor = t.accent, contentColor = Color.White),
    ) { Text(text, fontWeight = FontWeight.SemiBold) }
}

@Composable
public fun NoticeDetail(
    notice: Notice,
    modifier: Modifier = Modifier,
    notices: AppNotices? = null,
    onLink: NoticeLinkHandler? = null,
    image: NoticeImageContent? = null,
) {
    val t = noticeTheme
    val open = openLink(onLink)
    Column(modifier.fillMaxSize().background(t.background).verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(dateText(notice.publishedAt), style = t.caption, color = t.secondaryText)
        Text(notice.title, style = t.title, fontWeight = FontWeight.Bold, color = t.primaryText)
        val img = notice.image
        if (img != null && image != null) {
            image(img, Modifier.fillMaxWidth().aspectRatio(img.aspectRatio).clip(RoundedCornerShape(t.cornerRadius)).semantics { contentDescription = img.alt ?: "" })
        }
        Text(NoticeMarkdown.render(notice.body, t.accent), style = t.body, color = t.primaryText)
        val link = notice.link
        if (link != null) {
            PrimaryButton(link.label ?: stringResource(R.string.notices_open_link)) {
                notices?.linkTapped(notice)
                open(link)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
public fun ImportantNoticeCard(
    notices: AppNotices,
    onLink: NoticeLinkHandler? = null,
    image: NoticeImageContent? = null,
) {
    val state by notices.state.collectAsState()
    val notice = state.card ?: return
    val t = noticeTheme
    val scope = rememberCoroutineScope()
    val open = openLink(onLink)
    LaunchedEffect(notice.id) { notices.cardShown() }
    val close: () -> Unit = { scope.launch { notices.cardDismissed() } }
    val tap: () -> Unit = {
        val link = notice.link
        if (link == null) close() else {
            notices.linkTapped(notice)
            close()
            open(link)
        }
    }
    when (NoticeCardStyle.of(notice)) {
        NoticeCardStyle.SHEET -> ModalBottomSheet(
            onDismissRequest = close,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = t.background,
        ) {
            Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                val img = notice.image
                if (img != null && image != null) {
                    image(img, Modifier.fillMaxWidth().aspectRatio(img.aspectRatio).clip(RoundedCornerShape(t.cornerRadius)))
                }
                Text(notice.title, style = t.title, fontWeight = FontWeight.Bold, color = t.primaryText, textAlign = TextAlign.Center)
                Text(NoticeFormat.excerpt(notice.body), style = t.body, color = t.secondaryText, textAlign = TextAlign.Center, maxLines = 2)
                PrimaryButton(notice.link?.label ?: stringResource(R.string.notices_see), tap)
                TextButton(onClick = close) { Text(stringResource(R.string.notices_close), color = t.secondaryText) }
            }
        }
        NoticeCardStyle.MODAL -> AlertDialog(
            onDismissRequest = close,
            containerColor = t.background,
            title = { Text(notice.title, style = t.title, color = t.primaryText, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) },
            text = { Text(NoticeFormat.excerpt(notice.body), style = t.body, color = t.secondaryText, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) },
            confirmButton = { Box(Modifier.widthIn(max = 320.dp)) { PrimaryButton(stringResource(R.string.notices_ok), close) } },
        )
    }
}
