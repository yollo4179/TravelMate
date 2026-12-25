<script setup>
import { onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '@/piniaStores/AuthStore'
import { useUserStore } from '@/piniaStores/MyStore'
import {
  OAuthProvider,
  completeOAuthSignup,
  finishOAuthLogin,
  takeOAuthState,
} from '@/Services/OAuthService'

const Phase = Object.freeze({ WORKING: 'WORKING', NICKNAME: 'NICKNAME', FAILED: 'FAILED' })

const route = useRoute()
const router = useRouter()
const authStore = useAuthStore()
const userStore = useUserStore()
const phase = ref(Phase.WORKING)
const failure = ref('')
const nickname = ref('')
const submitting = ref(false)
let tempToken = ''

function fail(message) {
  failure.value = message
  phase.value = Phase.FAILED
}

function serverReason(error) {
  return error.response?.data?.message || error.response?.data || '로그인 중 문제가 생겼어요.'
}

function signIn(login) {
  authStore.setAccessToken(login.accessToken)
  userStore.setUser({
    uid: login.uid,
    nickname: login.nickname,
    profileImgUrl: login.profileImgUrl,
    role: login.role,
  })
  router.replace('/')
}

async function submitNickname() {
  if (!nickname.value.trim() || submitting.value) return
  submitting.value = true
  try {
    const result = await completeOAuthSignup(tempToken, nickname.value.trim())
    signIn(result.login)
  } catch (error) {
    failure.value = String(serverReason(error))
  } finally {
    submitting.value = false
  }
}

onMounted(async () => {
  const { code, state, error } = route.query
  const expected = takeOAuthState()
  if (error || !code) return fail('카카오 로그인이 취소되었거나 완료되지 않았어요.')
  if (!state || state !== expected) return fail('로그인 요청을 확인할 수 없어요. 처음부터 다시 시도해 주세요.')
  try {
    const result = await finishOAuthLogin(OAuthProvider.KAKAO, code)
    if (result.newUser) {
      tempToken = result.tempToken
      phase.value = Phase.NICKNAME
      return
    }
    signIn(result.login)
  } catch (failureError) {
    fail(String(serverReason(failureError)))
  }
})
</script>

<template>
  <div class="oauth-page">
    <div class="oauth-card">
      <p v-if="phase === Phase.WORKING">카카오 계정으로 로그인하는 중이에요…</p>

      <form v-else-if="phase === Phase.NICKNAME" @submit.prevent="submitNickname">
        <h2>처음 오셨네요</h2>
        <p>LiLi가 부를 닉네임을 정해 주세요.</p>
        <input v-model="nickname" maxlength="20" placeholder="닉네임" autofocus />
        <p v-if="failure" role="alert" class="error">{{ failure }}</p>
        <button type="submit" :disabled="submitting || !nickname.trim()">시작하기</button>
      </form>

      <template v-else>
        <p role="alert" class="error">{{ failure }}</p>
        <RouterLink to="/login">로그인 화면으로</RouterLink>
      </template>
    </div>
  </div>
</template>

<style scoped>
.oauth-page {
  display: flex;
  justify-content: center;
  align-items: center;
  min-height: 100vh;
  background-color: #f5f7fa;
}
.oauth-card {
  background: white;
  padding: 40px;
  border-radius: 12px;
  box-shadow: 0 4px 15px rgba(0, 0, 0, 0.1);
  width: 100%;
  max-width: 400px;
  display: grid;
  gap: 12px;
  text-align: center;
}
form {
  display: grid;
  gap: 12px;
}
input {
  padding: 12px;
  border: 1px solid #ddd;
  border-radius: 6px;
  font-size: 16px;
}
button {
  padding: 14px;
  background-color: #fee500;
  color: #191919;
  border: none;
  border-radius: 6px;
  font-size: 16px;
  font-weight: bold;
  cursor: pointer;
}
button:disabled {
  opacity: 0.5;
  cursor: default;
}
.error {
  color: #c62828;
}
</style>
