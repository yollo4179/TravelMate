import axios from 'axios'

// 카카오 길찾기는 서버가 대신 호출한다. REST 키를 브라우저에 두지 않기 위해서다.
function coordinates(origin, destination) {
  return {
    originLatitude: origin.latitude,
    originLongitude: origin.longitude,
    destinationLatitude: destination.latitude,
    destinationLongitude: destination.longitude,
  }
}

export async function fetchWalkwayRoute(origin, destination, preference = 'BROAD_FIRST') {
  const params = { ...coordinates(origin, destination), preference }
  return (await axios.get('/api/routes/walkway', { params })).data
}

export async function fetchTransportRoute(origin, destination) {
  return (await axios.get('/api/routes/transport', { params: coordinates(origin, destination) })).data
}

// 카카오 경로 좌표는 [경도, 위도] 순서다. 지도 SDK의 LatLng(위도, 경도)로 넘기기 전에 이름을 붙여 둔다.
export function walkwayPath(route) {
  return (route?.legs ?? [])
    .flatMap((leg) => leg.steps)
    .flatMap((step) => step.path)
    .map(([longitude, latitude]) => ({ latitude, longitude }))
}

export function fastestTransportMinutes(route) {
  const minutes = (route?.routes ?? []).map((candidate) => candidate.durationMinutes)
  return minutes.length ? Math.min(...minutes) : null
}

// 실패를 원인별로 나눈다. 서버 ErrorResponse의 code가 있으면 그대로 보여 서버 로그와 맞춰 볼 수 있게 한다.
export function routeFailureText(reason) {
  const status = reason?.response?.status
  if (!status) return '서버에 연결하지 못했어요'
  if (status === 401 || status === 403) return '로그인이 필요해요'
  const { code, message } = reason.response.data ?? {}
  return code ? `${message} (${code})` : `서버 오류 ${status}`
}
