import test from 'node:test'
import assert from 'node:assert/strict'
import { routeFailureText } from '../src/Services/RouteService.js'

test('route failures are told apart: network, login, server code, bare status', () => {
  assert.equal(routeFailureText(new Error('Network Error')), '서버에 연결하지 못했어요')
  assert.equal(routeFailureText({ response: { status: 403 } }), '로그인이 필요해요')
  assert.equal(
    routeFailureText({
      response: { status: 429, data: { code: 'ERR_ROUTE_002', message: '길찾기 API 사용량을 초과했습니다.' } },
    }),
    '길찾기 API 사용량을 초과했습니다. (ERR_ROUTE_002)',
  )
  assert.equal(routeFailureText({ response: { status: 502, data: '<html>' } }), '서버 오류 502')
})
