<script setup>
import { onBeforeUnmount, reactive, ref } from 'vue'
import { useAuthStore } from '@/piniaStores/AuthStore'
import { ConversationEvent, streamConversation } from '@/Services/ConversationService'
import { partialAnswerMessage } from '@/utils/PartialAnswer'

const authStore = useAuthStore()
const question = ref('')
const isBusy = ref(false)
const status = ref('')
const answer = reactive({ message: '', places: [], citations: [] })
const PHASE_LABELS = Object.freeze({
  ACCEPTED: '요청을 받았어요.',
  SELECTING: '검색 조건을 확인하고 있어요.',
  SEARCHING: '장소를 찾고 있어요.',
  EXPLAINING: '찾은 장소를 설명하고 있어요.',
})
let activeRequest

async function submit() {
  if (isBusy.value || !question.value.trim() || !authStore.accessToken) return
  isBusy.value = true
  status.value = '요청을 보내고 있어요.'
  Object.assign(answer, { message: '', places: [], citations: [] })
  activeRequest = new AbortController()
  let pendingAnswer = ''
  try {
    await streamConversation(
      { message: question.value.trim(), history: [] },
      {
        accessToken: authStore.accessToken,
        signal: activeRequest.signal,
        onEvent: ({ type, payload }) => {
          if (type === ConversationEvent.STATUS) status.value = PHASE_LABELS[payload] ?? ''
          if (type === ConversationEvent.RESULT && payload.type === 'PLACES') {
            answer.places = payload.data
          }
          if (type === ConversationEvent.ANSWER_DELTA) {
            pendingAnswer += payload
            answer.message = partialAnswerMessage(pendingAnswer)
          }
          if (type === ConversationEvent.COMPLETE) {
            answer.message = payload.message
            answer.citations = payload.citations ?? []
            if (payload.type === 'PLACES') answer.places = payload.data
            status.value = payload.termination === 'COMPLETED' ? '' : '설명을 완료하지 못했어요.'
          }
        },
      },
    )
  } catch (error) {
    // Incomplete model text must not survive as a verified answer after failure or cancellation.
    answer.message = ''
    answer.citations = []
    status.value = error.name === 'AbortError' ? '요청을 중단했어요.' : error.message
  } finally {
    isBusy.value = false
    activeRequest = undefined
  }
}

onBeforeUnmount(() => activeRequest?.abort())
</script>

<template>
  <section class="conversation-panel" aria-label="여행 장소 검색">
    <h2>어떤 장소를 찾고 있나요?</h2>
    <p v-if="!authStore.accessToken"><RouterLink to="/login">로그인</RouterLink> 후 검색할 수 있어요.</p>
    <form v-else @submit.prevent="submit">
      <label for="place-question">찾고 싶은 장소</label>
      <textarea id="place-question" v-model="question" maxlength="4000" :disabled="isBusy" required />
      <button type="submit" :disabled="isBusy || !question.trim()">검색</button>
      <button v-if="isBusy" type="button" @click="activeRequest?.abort()">중단</button>
    </form>
    <p role="status">{{ status }}</p>
    <ul v-if="answer.places.length" class="place-results">
      <li v-for="place in answer.places" :key="place.placeId">
        <strong>{{ place.name }}</strong>
        <p>{{ place.description }}</p>
      </li>
    </ul>
    <p class="answer" :aria-busy="isBusy">{{ answer.message }}</p>
    <blockquote v-for="(citation, index) in answer.citations" :key="index">
      {{ citation.quote }}
    </blockquote>
  </section>
</template>

<style scoped>
.conversation-panel { max-width: 48rem; margin: 2rem auto; padding: 1rem; }
textarea { display: block; width: 100%; min-height: 5rem; margin: 0.5rem 0; }
button { margin-right: 0.5rem; }
.place-results { padding-left: 1.5rem; }
.answer { white-space: pre-wrap; }
blockquote { border-left: 3px solid #64748b; margin-left: 0; padding-left: 1rem; }
</style>
