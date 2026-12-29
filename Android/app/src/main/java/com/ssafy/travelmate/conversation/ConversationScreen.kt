package com.ssafy.travelmate.conversation

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage

@Composable
fun ConversationScreen(viewModel: ConversationViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LifecycleStartEffect(viewModel) {
        viewModel.onVoiceScreenVisible()
        onStopOrDispose { viewModel.onVoiceScreenHidden() }
    }
    val list = rememberLazyListState()
    val avatar = viewModel.catalog.avatar(
        if (state.busy) "THINKING" else state.reply?.emotion ?: "HAPPY"
    )
    LaunchedEffect(state.messages.size, state.progress, state.reply, state.live.isNotEmpty()) {
        val index = state.messages.indexOfLast { it.role == Role.USER }
        if (index >= 0) list.scrollToItem(index)
    }
    if (state.settingsOpen) SearchSettings(state, viewModel)
    Column(
        Modifier.fillMaxSize().imePadding().background(Color(0xfff8f7f2))
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().background(
                Brush.horizontalGradient(listOf(Color(0xffd8edfa), Color(0xffeef7ef)))
            ).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AsyncImage(
                model = "file:///android_asset/lili/${avatar.file}",
                contentDescription = "LiLi · ${avatar.visual_description}",
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                modifier = Modifier.size(68.dp)
            )
            Column(Modifier.weight(1f).padding(start = 8.dp)) {
                Text("여행 메이트 LiLi", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (state.busy) "검색 근거와 질문을 확인하고 있어요…" else avatar.usage,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            TextButton(
                onClick = { viewModel.openSettings(true) },
                enabled = !state.busy,
                modifier = Modifier.testTag("conversation_settings")
            ) { Text("검색 설정") }
        }
        LazyColumn(
            state = list,
            modifier = Modifier.weight(1f).fillMaxWidth().testTag("conversation_messages"),
            contentPadding = PaddingValues(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (state.messages.isEmpty()) {
                item {
                    Text(
                        "안녕! 원하는 여행지나 조건을 알려줘요.\n추천 이유와 확인한 원문을 함께 보여드릴게요.",
                        style = MaterialTheme.typography.bodyLarge
                    )
                }
            }
            itemsIndexed(state.messages) { index, message ->
                MessageBubble(message, "message_$index", state, viewModel)
            }
            if (state.live.isNotEmpty()) {
                item { MessageBubble(Bubble(Role.ASSISTANT, state.live + "▍"), "streaming", state, viewModel) }
            }
            if (state.busy) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = state.progress,
                            modifier = Modifier.weight(1f).testTag("conversation_progress"),
                            style = MaterialTheme.typography.bodySmall
                        )
                        TextButton(
                            onClick = viewModel::cancel,
                            modifier = Modifier.testTag("conversation_cancel")
                        ) { Text("취소") }
                    }
                }
            }
            state.reply?.let { reply ->
                item { ReplyContent(reply, state, viewModel) }
            }
        }
        Composer(state, viewModel)
    }
}

@Composable
private fun MessageBubble(
    message: Bubble,
    key: String,
    state: ConversationState,
    viewModel: ConversationViewModel
) {
    val user = message.role == Role.USER
    Box(Modifier.fillMaxWidth(), contentAlignment = if (user) Alignment.CenterEnd else Alignment.CenterStart) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.9f).testTag(key),
            color = if (user) Color(0xff176ec1) else Color.White,
            contentColor = if (user) Color.White else Color(0xff244064),
            shape = RoundedCornerShape(18.dp)
        ) {
            Column(Modifier.padding(14.dp)) {
                Text(message.text, style = MaterialTheme.typography.bodyMedium)
                Quotes("판단 근거", message.citations, key, state, viewModel)
            }
        }
    }
}

@Composable
private fun ReplyContent(reply: Reply, state: ConversationState, viewModel: ConversationViewModel) {
    if (!state.busy) {
        state.choices.forEachIndexed { index, choice ->
            OutlinedButton(
                onClick = { viewModel.choose(choice) },
                modifier = Modifier.testTag("conversation_choice_$index")
            ) { Text(choice.label) }
        }
        reply.accessGuide?.let { guide ->
            ExternalLink(guide.label + " ↗", guide.url, "conversation_access")
            if (guide.canIgnoreBodyCondition) {
                OutlinedButton(
                    onClick = viewModel::searchWithoutBodyCondition,
                    modifier = Modifier.testTag("conversation_without_body")
                ) { Text(WITHOUT_BODY) }
            }
        }
    }
    if (reply.places.isNotEmpty()) {
        val applied = appliedLabel(reply.location, state.areas)
        if (applied.isNotEmpty()) Text(applied, style = MaterialTheme.typography.titleSmall)
        PlaceStrip(reply.places, reply.notes, state, viewModel)
    }
    reply.partlyConfirmed?.takeIf { it.items.isNotEmpty() }?.let { section ->
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        Text("조건이 딱 확인되지는 않은 곳", style = MaterialTheme.typography.titleMedium)
        section.line?.let { Text(it.text) }
        Text(
            "‘확실하지 않음’은 비슷한 글은 있지만 딱 맞는지 모르는 조건이고, ‘못 찾음’은 뚜렷한 근거를 못 찾은 조건이야.",
            style = MaterialTheme.typography.bodySmall
        )
        PlaceStrip(section.items, section.placeNotes, state, viewModel)
    }
    if (!state.busy && !reply.unconfirmed?.items.isNullOrEmpty()) {
        OutlinedButton(
            onClick = viewModel::showUnconfirmed,
            modifier = Modifier.testTag("conversation_more_candidates")
        ) { Text(MORE_CANDIDATES) }
    }
    if (reply.type == ReplyType.PLANNING_JOB) {
        Text(
            "작업 ${reply.jobId.orEmpty()} · ${reply.jobStatusText}",
            modifier = Modifier.testTag("conversation_plan_job")
        )
        TextButton(
            onClick = viewModel::checkPlanningJob,
            enabled = !state.busy,
            modifier = Modifier.testTag("conversation_plan_status")
        ) { Text("작업 상태 확인") }
    }
    reply.drafts.forEachIndexed { index, draft ->
        Text(
            draft.title,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("draft_${index}_title")
        )
        draft.stops.forEach { stop ->
            Text(
                "${stop.sequence}. ${stop.name} · ${stop.stayMinutes}분",
                modifier = Modifier.testTag("draft_${index}_stop_${stop.sequence}")
            )
            stop.explanation?.let { Text(it) }
        }
        draft.warnings.forEach { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun Composer(state: ConversationState, viewModel: ConversationViewModel) {
    Surface(shadowElevation = 6.dp, color = Color.White) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
            listOf(state.optionsError, state.error).filter { it.isNotEmpty() }.forEach {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "찾는 범위 · ${state.scope}",
                    modifier = Modifier.weight(1f).testTag("conversation_scope"),
                    style = MaterialTheme.typography.bodySmall
                )
                if (state.filters.useArea) {
                    TextButton(
                        onClick = { viewModel.setFilters(state.filters.copy(useArea = false)) },
                        enabled = !state.busy,
                        modifier = Modifier.testTag("conversation_clear_radius")
                    ) { Text("반경 제한 끄기") }
                }
            }
            state.selected?.let {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "고른 장소 · ${it.name} (\"여기서 1km 안\"처럼 말할 수 있어요)",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall
                    )
                    TextButton(
                        onClick = { viewModel.select(null) },
                        modifier = Modifier.testTag("conversation_clear_place")
                    ) { Text("해제") }
                }
            }
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Intent.entries.forEach { intent ->
                    FilterChip(
                        selected = state.intent == intent,
                        onClick = { viewModel.setIntent(intent) },
                        enabled = !state.busy,
                        modifier = Modifier.testTag("intent_${intent.name}"),
                        label = { Text(intent.label) }
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = state.draft,
                    onValueChange = viewModel::setDraft,
                    enabled = !state.busy,
                    placeholder = { Text("가고 싶은 곳, 궁금한 점을 적어주세요…") },
                    maxLines = 3,
                    modifier = Modifier.weight(1f).testTag("conversation_input"),
                    shape = RoundedCornerShape(16.dp)
                )
                IconButton(
                    onClick = viewModel::send,
                    enabled = !state.busy && state.draft.isNotBlank(),
                    modifier = Modifier.testTag("conversation_send")
                ) {
                    val description = when {
                        state.busy -> "메시지 전송, 답변 대기 중"
                        state.draft.isBlank() -> "메시지 전송, 입력 필요"
                        else -> "메시지 전송, 전송 가능"
                    }
                    Icon(Icons.Default.Send, contentDescription = description)
                }
            }
            VoiceControls(state.busy, viewModel)
        }
    }
}

@Composable
private fun VoiceControls(busy: Boolean, viewModel: ConversationViewModel) {
    val voice by viewModel.voiceState.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    val permission = Manifest.permission.RECORD_AUDIO
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        viewModel.microphonePermissionResult(
            granted = granted,
            canAskAgain = activity?.shouldShowRequestPermissionRationale(permission) == true
        )
    }
    val listening = voice.microphone == MicrophoneState.LISTENING
    val requesting = voice.microphone == MicrophoneState.REQUESTING_PERMISSION
    val microphoneDescription = when {
        busy -> "마이크, 답변 대기 중 사용 불가"
        requesting -> "마이크, 권한 확인 중"
        listening -> "마이크, 듣는 중, 음성 입력 멈추기"
        else -> "마이크, 대기 중, 음성 입력 시작"
    }
    val readingDescription = when (voice.reading) {
        ReadingState.OFF -> "LiLi 읽기 꺼짐, 켜기"
        ReadingState.PREPARING -> "LiLi 읽기 켜짐, 음성 준비 중, 끄기"
        ReadingState.PLAYING -> "LiLi 읽기 켜짐, 읽는 중, 끄기"
        ReadingState.READY, ReadingState.PAUSED -> "LiLi 읽기 켜짐, 끄기"
    }
    if (voice.message.isNotEmpty()) {
        Text(
            voice.message,
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("voice_error").semantics { liveRegion = LiveRegionMode.Polite }
        )
    }
    if (listening) {
        Text(
            "듣는 중… ${voice.partial}",
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            modifier = Modifier.testTag("voice_partial")
        )
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        TextButton(
            enabled = !busy && !requesting,
            onClick = {
                val granted = activity != null &&
                    ContextCompat.checkSelfPermission(activity, permission) == PackageManager.PERMISSION_GRANTED
                if (viewModel.microphonePressed(granted)) launcher.launch(permission)
            },
            modifier = Modifier.testTag("voice_microphone").semantics { contentDescription = microphoneDescription }
        ) { Text(if (listening) "멈추기" else "말하기") }
        Text(
            "버튼은 고르지 않아도 돼요.",
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.labelSmall
        )
        TextButton(
            onClick = viewModel::toggleReading,
            modifier = Modifier.testTag("voice_reading").semantics { contentDescription = readingDescription }
        ) { Text(if (voice.readingEnabled) "읽기 끄기" else "읽기 켜기") }
    }
}
