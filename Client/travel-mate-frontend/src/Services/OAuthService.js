import axios from 'axios'

// Web social login. The browser goes to the provider's page and returns with a code; the server exchanges it and finds
// the same account the Android app uses for that provider user.
export const OAuthProvider = Object.freeze({ KAKAO: 'KAKAO' })

const CALLBACK_PATHS = Object.freeze({ [OAuthProvider.KAKAO]: '/oauth/kakao' })
const STATE_KEY = 'travelmate.oauthState'

export function callbackUrl(provider) {
  return `${window.location.origin}${CALLBACK_PATHS[provider]}`
}

// The state ties the returning browser to the login it started, so a code from elsewhere is not accepted.
export async function startOAuthLogin(provider) {
  const state = crypto.randomUUID()
  sessionStorage.setItem(STATE_KEY, state)
  const { data } = await axios.get(`/api/auth/oauth/${provider}/authorize-url`, {
    params: { redirectUri: callbackUrl(provider), state },
  })
  window.location.assign(data.url)
}

export function takeOAuthState() {
  const state = sessionStorage.getItem(STATE_KEY)
  sessionStorage.removeItem(STATE_KEY)
  return state
}

export async function finishOAuthLogin(provider, code) {
  const { data } = await axios.post('/api/auth/login/oauth/web', {
    provider,
    code,
    redirectUri: callbackUrl(provider),
  })
  return data
}

export async function completeOAuthSignup(tempToken, nickname) {
  const { data } = await axios.post(
    '/api/auth/signup/oauth/web',
    { nickname },
    { headers: { Authorization: `Bearer ${tempToken}` } },
  )
  return data
}
