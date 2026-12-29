package com.ssafy.travelmate.conversation

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import com.ssafy.travelmate.common.components.base.*
import com.ssafy.travelmate.common.components.ThinkingBox.LiLi.*
import com.ssafy.travelmate.common.components.ThinkingBox.me.MyBubble
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ssafy.travelmate.R

@Composable
fun ConversationScreen(viewModel: ConversationViewModel, onMap: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val voice by viewModel.voiceState.collectAsStateWithLifecycle()
    LifecycleStartEffect(viewModel) {
        viewModel.onVoiceScreenVisible()
        onStopOrDispose { viewModel.onVoiceScreenHidden() }
    }
    var chatting by rememberSaveable { mutableStateOf(false) }
    var openKeyboard by remember { mutableStateOf(false) }
    val microphone = rememberMicrophone(voice, state.busy, viewModel)
    val listening = voice.microphone == MicrophoneState.LISTENING
    var startedByVoice by remember { mutableStateOf(false) }
    LaunchedEffect(listening) {
        if (listening && !chatting) {
            startedByVoice = true
            chatting = true
        } else if (!listening && startedByVoice) {
            // 받아 적은 글이 있으면 확인하고 보낼 수 있게 대화창에 남고, 없으면 처음 화면으로 돌아간다.
            startedByVoice = false
            chatting = viewModel.state.value.draft.isNotBlank()
        }
    }
    BackHandler(enabled = chatting) {
        if (listening) viewModel.cancel() else chatting = false
    }
    if (state.settingsOpen) {
        SearchSettings(
            state,
            viewModel::openSettings,
            viewModel::menu,
            viewModel::setFilters,
            viewModel::movePin,
            viewModel::toggleExpanded,
            viewModel::setTimes,
            viewModel::showRoute,
            viewModel::setMapError
        )
    }
    Box(Modifier.fillMaxSize()) {
        Image(
            painter = painterResource(R.drawable.bg_harbor),
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop
        )
        if (chatting || listening) {
            ChatRoom(
                state = state,
                voice = voice,
                microphone = microphone,
                viewModel = viewModel,
                openKeyboard = openKeyboard,
                onKeyboard = {
                    startedByVoice = false
                    openKeyboard = true
                    chatting = true
                },
                onKeyboardOpened = { openKeyboard = false },
                onBack = { chatting = false },
                onMap = onMap
            )
        } else {
            val inviting = viewModel.catalog.avatar("EXCITED")
            LiLiWelcome(
                imageFile = inviting.file,
                description = inviting.visual_description,
                line = when {
                    voice.message.isNotEmpty() -> voice.message
                    state.messages.isNotEmpty() -> "이어서 이야기해 볼까요?"
                    else -> "안녕! 오늘은 어디로 떠나볼까요?\n글이나 말로 편하게 이야기해 주세요."
                },
                voiceEnabled = microphone.enabled,
                voiceDescription = microphone.description,
                onKeyboard = {
                    openKeyboard = true
                    chatting = true
                },
                onVoice = microphone.onPress
            )
        }
    }
}

@Composable
private fun ChatRoom(
    state: ConversationState,
    voice: VoiceState,
    microphone: Microphone,
    viewModel: ConversationViewModel,
    openKeyboard: Boolean,
    onKeyboard: () -> Unit,
    onKeyboardOpened: () -> Unit,
    onBack: () -> Unit,
    onMap: () -> Unit
) {
    val focus = remember { FocusRequester() }
    val listening = voice.microphone == MicrophoneState.LISTENING
    val list = rememberLazyListState()
    LaunchedEffect(state.messages.size, state.progress, state.reply, state.live.isNotEmpty()) {
        val index = state.messages.indexOfLast { it.role == Role.USER }
        if (index >= 0) list.scrollToItem(index)
    }
    var openedPlace by rememberSaveable { mutableStateOf<Long?>(null) }
    val actions = PlaceActions(
        onSelect = viewModel::select,
        onRoute = { place ->
            openedPlace = null
            viewModel.showRoute(place)
            onMap()
        },
        onExpand = viewModel::toggleExpanded,
        onOpen = { openedPlace = it.placeId }
    )
    val detail = remember(state.reply, openedPlace) { state.reply.placeDetail(openedPlace) }
    if (detail != null) PlacePopup(detail, state, actions) { openedPlace = null }
    // 답이 바뀌어 그 장소가 사라졌으면, 나중에 같은 장소가 나와도 저절로 열리지 않게 잊는다.
    LaunchedEffect(detail == null) { if (detail == null) openedPlace = null }

    val avatar = viewModel.catalog.avatar(
        if (state.busy) "THINKING" else state.reply?.emotion ?: "HAPPY"
    )
    BaseChatPanel(
        header = {
            LiLiHeader(
                status = if (state.busy) "찾아보고 있어요…" else "LiLi",
                reading = voice.readingEnabled,
                readingDescription = readingDescription(voice.reading),
                settingsEnabled = !state.busy,
                onBack = onBack,
                onReading = viewModel::toggleReading,
                onSettings = { viewModel.openSettings(true) }
            )
        },
        scene = { modifier ->
            LiLiStage(
                avatar.file,
                avatar.visual_description,
                modifier,
                line = if (listening) "듣고 있어요! 말씀해 주세요 🥰" else ""
            )
        },
        messages = { modifier ->
            if (listening) {
                LiLiListening(
                    spoken = voice.partial,
                    onKeyboard = {
                        microphone.onPress()
                        onKeyboard()
                    },
                    onFinish = microphone.onPress,
                    onCancel = viewModel::cancel,
                    modifier = modifier
                )
            } else {
                ChatMessages(state, viewModel, actions, list, modifier)
            }
        },
        input = {
            if (!listening) {
                // 입력칸이 생긴 뒤에 불러야 하므로 입력칸과 같은 자리에 둔다.
                LaunchedEffect(openKeyboard) {
                    if (openKeyboard) {
                        focus.requestFocus()
                        onKeyboardOpened()
                    }
                }
                ChatInput(state, voice, microphone, viewModel, focus)
            }
        }
    )
}

@Composable
private fun ChatMessages(
    state: ConversationState,
    viewModel: ConversationViewModel,
    actions: PlaceActions,
    list: LazyListState,
    modifier: Modifier
) {
    LazyColumn(
        state = list,
        modifier = modifier.testTag("conversation_messages"),
        contentPadding = PaddingValues(start = ChatStyle.padding, end = ChatStyle.padding, bottom = ChatStyle.padding),
        verticalArrangement = Arrangement.spacedBy(ChatStyle.gap)
    ) {
        if (state.messages.isEmpty()) {
            item {
                LiLiBubble("안녕! 원하는 여행지나 조건을 알려줘요. 추천 이유와 확인한 원문을 함께 보여드릴게요.", "conversation_greeting")
            }
        }
        itemsIndexed(state.messages) { index, message ->
            val tag = "message_$index"
            if (message.role == Role.USER) {
                MyBubble(message.text, tag)
            } else {
                LiLiBubble(message.text, tag) {
                    Quotes("판단 근거", message.citations, tag, state.expanded, actions.onExpand)
                }
            }
        }
        if (state.live.isNotEmpty()) item { LiLiStreamingBubble(state.live) }
        if (state.busy) item { LiLiThinkingBox(state.progress, viewModel::cancel) }
        state.reply?.let { reply ->
            item {
                ReplyContent(
                    reply,
                    state,
                    actions,
                    viewModel::choose,
                    viewModel::searchWithoutBodyCondition,
                    viewModel::showUnconfirmed,
                    viewModel::checkPlanningJob
                )
            }
        }
    }
}

@Composable
private fun ChatInput(
    state: ConversationState,
    voice: VoiceState,
    microphone: Microphone,
    viewModel: ConversationViewModel,
    focus: FocusRequester
) {
    BaseInputBar(
        value = state.draft,
        onValueChange = viewModel::setDraft,
        onSend = viewModel::send,
        enabled = !state.busy,
        hint = "가고 싶은 곳을 적어주세요",
        focus = focus,
        notice = { InputNotice(state, voice) },
        options = { SearchOptionsBar(state, viewModel::setFilters, viewModel::select, viewModel::setIntent) },
        trailing = {
            BaseRoundButton(
                icon = ImageVector.vectorResource(R.drawable.ic_mic),
                description = microphone.description,
                onClick = microphone.onPress,
                modifier = Modifier.testTag("voice_microphone"),
                tint = ChatStyle.muted,
                enabled = microphone.enabled
            )
        }
    )
}

@Composable
private fun ReplyContent(
    reply: Reply,
    state: ConversationState,
    actions: PlaceActions,
    onChoose: (SearchChoice) -> Unit,
    onWithoutBody: () -> Unit,
    onMore: () -> Unit,
    onCheckPlan: () -> Unit
) {
    if (!state.busy) {
        state.choices.forEachIndexed { index, choice ->
            OutlinedButton(
                onClick = { onChoose(choice) },
                modifier = Modifier.testTag("conversation_choice_$index")
            ) { Text(choice.label) }
        }
        reply.accessGuide?.let { guide ->
            ExternalLink(guide.label + " ↗", guide.url, "conversation_access")
            if (guide.canIgnoreBodyCondition) {
                OutlinedButton(
                    onClick = onWithoutBody,
                    modifier = Modifier.testTag("conversation_without_body")
                ) { Text(WITHOUT_BODY) }
            }
        }
    }
    if (reply.places.isNotEmpty()) {
        val applied = appliedLabel(reply.location, state.areas)
        if (applied.isNotEmpty()) Text(applied, style = MaterialTheme.typography.titleSmall)
        PlaceStrip(reply.places, reply.notes, state, actions)
    }
    reply.partlyConfirmed?.takeIf { it.items.isNotEmpty() }?.let { section ->
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        Text("조건이 딱 확인되지는 않은 곳", style = MaterialTheme.typography.titleMedium)
        section.line?.let { Text(it.text) }
        Text(
            "‘확실하지 않음’은 비슷한 글은 있지만 딱 맞는지 모르는 조건이고, ‘못 찾음’은 뚜렷한 근거를 못 찾은 조건이야.",
            style = MaterialTheme.typography.bodySmall
        )
        PlaceStrip(section.items, section.placeNotes, state, actions)
    }
    if (!state.busy && !reply.unconfirmed?.items.isNullOrEmpty()) {
        OutlinedButton(
            onClick = onMore,
            modifier = Modifier.testTag("conversation_more_candidates")
        ) { Text(MORE_CANDIDATES) }
    }
    if (reply.type == ReplyType.PLANNING_JOB) {
        Text(
            "작업 ${reply.jobId.orEmpty()} · ${reply.jobStatusText}",
            modifier = Modifier.testTag("conversation_plan_job")
        )
        TextButton(
            onClick = onCheckPlan,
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
private fun SearchOptionsBar(
    state: ConversationState,
    onFilters: (SearchFilters) -> Unit,
    onSelect: (Place?) -> Unit,
    onIntent: (Intent) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "찾는 범위 · ${state.scope}",
            modifier = Modifier.weight(1f).testTag("conversation_scope"),
            style = MaterialTheme.typography.bodySmall
        )
        if (state.filters.useArea) {
            TextButton(
                onClick = { onFilters(state.filters.copy(useArea = false)) },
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
                onClick = { onSelect(null) },
                modifier = Modifier.testTag("conversation_clear_place")
            ) { Text("해제") }
        }
    }
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(ChatStyle.small)
    ) {
        Intent.entries.forEach { intent ->
            BaseTag(
                text = intent.label,
                selected = state.intent == intent,
                onClick = { onIntent(intent) },
                enabled = !state.busy,
                modifier = Modifier.testTag("intent_${intent.name}")
            )
        }
    }
}

@Composable
private fun InputNotice(state: ConversationState, voice: VoiceState) {
    listOf(state.optionsError, state.error).filter { it.isNotEmpty() }.forEach {
        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
    if (voice.message.isNotEmpty()) {
        Text(
            voice.message,
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("voice_error").semantics { liveRegion = LiveRegionMode.Polite }
        )
    }
}

private class Microphone(val enabled: Boolean, val description: String, val onPress: () -> Unit)

@Composable
private fun rememberMicrophone(voice: VoiceState, busy: Boolean, viewModel: ConversationViewModel): Microphone {
    val activity = LocalActivity.current
    val permission = Manifest.permission.RECORD_AUDIO
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        viewModel.microphonePermissionResult(
            granted = granted,
            canAskAgain = activity?.shouldShowRequestPermissionRationale(permission) == true
        )
    }
    val requesting = voice.microphone == MicrophoneState.REQUESTING_PERMISSION
    return Microphone(
        enabled = !busy && !requesting,
        description = when {
            busy -> "마이크, 답변 대기 중 사용 불가"
            requesting -> "마이크, 권한 확인 중"
            else -> "마이크, 대기 중, 음성 입력 시작"
        },
        onPress = {
            val granted = activity != null &&
                ContextCompat.checkSelfPermission(activity, permission) == PackageManager.PERMISSION_GRANTED
            if (viewModel.microphonePressed(granted)) launcher.launch(permission)
        }
    )
}

private fun readingDescription(reading: ReadingState) = when (reading) {
    ReadingState.OFF -> "LiLi 읽기 꺼짐, 켜기"
    ReadingState.PREPARING -> "LiLi 읽기 켜짐, 음성 준비 중, 끄기"
    ReadingState.PLAYING -> "LiLi 읽기 켜짐, 읽는 중, 끄기"
    ReadingState.READY, ReadingState.PAUSED -> "LiLi 읽기 켜짐, 끄기"
}
