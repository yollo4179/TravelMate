# 서버 오류 코드 목록

서버가 응답하는 모든 오류 코드입니다. 응답 모양은 `{"status", "code", "message", "detail"?}`이고, 클라이언트는 `code`로 분기합니다.

- **기준은 코드입니다.** 이 표의 `code` 열은 `ErrorCodeCatalogTest`가 실제 enum과 비교합니다. 코드를 추가·삭제하고 이 표를 고치지 않으면 테스트가 실패합니다.
- 경로는 모두 `Server/TravelMate/src/main/java/com/yollo/TravelMate/` 아래입니다.

## 규칙

- 새 오류 코드는 그 분야의 `domain/<분야>/exception/<분야>ErrorCode`(`ErrorType` 구현 enum)에 넣습니다. 분야 enum이 없으면 새로 만듭니다. 공통 enum에 모으지 않습니다.
- 응답 `code` 값(`ERR_*`)은 클라이언트와의 약속이라 바꾸지 않습니다. 상수 이름과 문구는 바꿔도 됩니다. 분야 사이에 같은 `code`를 쓰면 안 됩니다.
- 특정 코드만의 처리(헤더, 로그 수준, 알림)는 `ErrorCodeHandler` 구현(`@Component`)으로 붙입니다. 핸들러가 없는 코드는 `GlobalExceptionHandler`가 기본 처리(정해진 상태, 문구, warn 로그)합니다.
- 검사 애너테이션 위반을 분야 코드로 응답하려면 `ValidationErrorMapping` 구현(`@Component`)을 둡니다.

## 처리 흐름

```
throw new ErrorCodeException(XxxErrorCode.Y)
  → GlobalExceptionHandler → ErrorCodeHandlerRegistry(코드 → 핸들러 Map)
      핸들러 있음: handler.handle(e)
      핸들러 없음: 기본 응답 + warn 로그

@Latitude 등 검사 애너테이션 위반 (ConstraintViolationException)
  → GlobalExceptionHandler → ValidationErrorMappingRegistry(애너테이션 → 매핑 Map)
      매핑 있음: 매핑의 코드 + detail
      매핑 없음: ERR_BAD_REQUEST
```

## 코드 표

| 분야 | enum (경로) | 상수 | HTTP | code | 문구 | 특별 처리 |
|---|---|---|---|---|---|---|
| 인증 | `AuthErrorCode` (`domain/auth/exception/`) | `ACCESS_TOKEN_EXPIRED` | 401 | `ERR_ACCESS_TOKEN_EXPIRED` | Access token has expired. Please refresh. | 웹·안드로이드가 토큰 갱신에 씀 (`AuthErrorCodeContractTest`) |
| 인증 | `AuthErrorCode` | `REFRESH_TOKEN_EXPIRED` | 401 | `ERR_REFRESH_TOKEN_EXPIRED` | Refresh token has expired. Please login again. | 웹·안드로이드가 재로그인에 씀 |
| 인증 | `AuthErrorCode` | `TEMP_TOKEN_EXPIRED` | 401 | `ERR_TEMP_TOKEN_EXPIRED` | Signup time has expired. Please try again. | 웹·안드로이드가 가입 재시작에 씀 |
| 인증 | `AuthErrorCode` | `TOKEN_INVALID` | 401 | `ERR_TOKEN_INVALID` | Invalid or tampered access token. | |
| 인증 | `AuthErrorCode` | `REFRESH_TOKEN_MISMATCH` | 401 | `ERR_USER_INVALID` | 리프레시 토큰이 일치하지 않습니다. | |
| 사용자 | `UserErrorCode` (`domain/user/exception/`) | `DUPLICATED_USER_ID` | 409 | `ERR_USER_001` | 이미 존재하는 아이디입니다. | |
| 사용자 | `UserErrorCode` | `DUPLICATED_NICKNAME` | 409 | `ERR_USER_002` | 이미 존재하는 닉네임입니다. | |
| 사용자 | `UserErrorCode` | `NOT_FOUND` | 404 | `ERR_USER_003` | 존재하지 않는 사용자입니다. | |
| 방 | `RoomErrorCode` (`domain/room/exception/`) | `NOT_FOUND` | 404 | `ERR_ROOM_001` | 존재하지 않는 방입니다. | |
| 방 | `RoomErrorCode` | `INVALID_PASSWORD` | 400 | `ERR_ROOM_002` | 비밀번호가 일치하지 않습니다. | |
| 방 | `RoomErrorCode` | `MEMBER_NOT_FOUND` | 404 | `ERR_ROOM_003` | 방에 참여하고 있지 않은 사용자입니다. | |
| 계획 | `PlanErrorCode` (`domain/plan/exception/`) | `NO_CANDIDATES` | 404 | `ERR_PLAN_001` | 검색 결과가 없어 플랜을 생성할 수 없습니다. | |
| 계획 | `PlanErrorCode` | `LLM_PARSE_FAILED` | 422 | `ERR_PLAN_002` | AI 응답을 해석할 수 없습니다. 다시 시도해주세요. | |
| 계획 | `PlanErrorCode` | `EMPTY_PINS` | 422 | `ERR_PLAN_003` | 생성된 플랜에 장소가 없습니다. | |
| 계획 | `PlanErrorCode` | `ALL_HALLUCINATED` | 422 | `ERR_PLAN_004` | 유효한 장소를 찾지 못했습니다. 다시 시도해주세요. | |
| 핀 세부 활동 | `PinActivityErrorCode` (`domain/pin/exception/`) | `LLM_PARSE_FAILED` | 422 | `ERR_PIN_ACT_001` | AI 응답을 해석할 수 없습니다. 다시 시도해주세요. | |
| 핀 세부 활동 | `PinActivityErrorCode` | `EMPTY` | 422 | `ERR_PIN_ACT_002` | 생성된 세부 활동이 없습니다. | |
| 핀 세부 활동 | `PinActivityErrorCode` | `PIN_MISMATCH` | 422 | `ERR_PIN_ACT_003` | 요청한 핀과 다른 응답이 생성되었습니다. 다시 시도해주세요. | |
| 핀 세부 활동 | `PinActivityErrorCode` | `HALLUCINATION_SUSPECTED` | 422 | `ERR_PIN_ACT_004` | 장소 정보가 부족하여 신뢰할 수 있는 세부 활동을 생성하지 못했습니다. | |
| 길찾기 | `RouteErrorCode` (`domain/route/exception/`) | `INVALID_REQUEST` | 400 | `ERR_ROUTE_001` | 길찾기 요청이 올바르지 않습니다. | `@Latitude`/`@Longitude` 위반도 이 코드 + `detail` (`RouteValidationErrorMapping`) |
| 길찾기 | `RouteErrorCode` | `QUOTA_EXCEEDED` | 429 | `ERR_ROUTE_002` | 길찾기 API 사용량을 초과했습니다. | `RouteQuotaExceededHandler`: `Retry-After`(한국 자정까지 초) |
| 길찾기 | `RouteErrorCode` | `SERVER_UNAVAILABLE` | 503 | `ERR_ROUTE_003` | 길찾기 서버에 연결할 수 없습니다. | `RouteServerUnavailableHandler`: error 로그 |

## enum 밖의 코드

| code | HTTP | 만드는 곳 | 언제 |
|---|---|---|---|
| `ERR_BAD_REQUEST` | 400 | `GlobalExceptionHandler` | DTO 검증 실패, 형식이 틀린 본문·요청 값, `IllegalArgumentException`, 매핑이 없는 검사 애너테이션 위반. 거절한 값과 trace는 응답과 로그에 싣지 않습니다 |
| `ERR_OAUTH_SETUP` | 503 | `GlobalExceptionHandler` (`OAuthSetupException`) | 소셜 로그인 서버 설정이 빠졌을 때 (예: `KAKAO_CLIENT_SECRET` 미설정) |
| `ERR_UNKNOWN_401` | - | 안드로이드 `AuthInterceptor` | 서버 응답이 아님. 위 토큰 코드가 아닌 401을 받으면 안드로이드가 붙이는 값 |
