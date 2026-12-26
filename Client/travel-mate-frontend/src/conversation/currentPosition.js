const TIMEOUT_MS = 10000
const MAXIMUM_AGE_MS = 60000

export const PositionFailure = Object.freeze({ DENIED: 'DENIED', UNAVAILABLE: 'UNAVAILABLE' })

// 브라우저는 이 함수를 부를 때 위치 권한을 묻는다. 서버가 현재 위치가 필요하다고 답했을 때만 부른다.
export function currentPosition() {
  return new Promise((resolve) => {
    if (!navigator.geolocation) {
      resolve({ failure: PositionFailure.UNAVAILABLE })
      return
    }
    navigator.geolocation.getCurrentPosition(
      ({ coords }) =>
        resolve({ current: { latitude: coords.latitude, longitude: coords.longitude } }),
      (error) =>
        resolve({
          failure:
            error.code === error.PERMISSION_DENIED
              ? PositionFailure.DENIED
              : PositionFailure.UNAVAILABLE,
        }),
      { timeout: TIMEOUT_MS, maximumAge: MAXIMUM_AGE_MS },
    )
  })
}
