# TravelMate 추천 인계 문서 (V3 기준)

2026-12-30. 브랜치는 `feat/search-reviews-location`이다. 이 문서는 추천 대화만 다룬다. 일정 만들기, 로그인, 안드로이드는 넣지 않았다.

## 1. 지금 상태

- 추천을 정하는 방법은 **V3**다. 설정은 `CONVERSATION_DECISION=GROUPS_OF_5`이고 서버와 compose의 기본값이다. `STAGED`를 주면 이전 방식(D)으로 돌아간다. D의 코드는 남아 있다.
- V3는 미리 정한 켜는 조건 7개 중 3개를 못 넘었지만 **Vincent가 2026-12-30에 켜기로 정했다.** 기본값으로 바꾼 뒤 앱을 띄우거나 테스트를 돌려 보지는 않았다.
- **시험 DB로만 띄운다.** 원본 DB에는 V3가 쓰는 `place_containment` 표와 새 후기가 없다.
- 새 검색(문장 추가, 두 번 찾기)은 기준을 못 넘어 꺼 두었다.
- 원격에는 `62166c6`까지 올라가 있다. V3를 기본으로 바꾼 커밋과 이 문서는 아직 로컬에만 있다.

## 2. 질문 하나가 지나가는 길

웹(Vue) → 서버(Spring, 8080) → 검색 서버(FastAPI, gRPC) → PostgreSQL(pgvector). LLM은 서버만 부른다.

| 순서 | 하는 일 | 누가 | 코드 |
|---|---|---|---|
| 1 | 추천인지 대화인지 정하고 검색 문장을 만든다 | gpt-5.4-mini | `LiliRouterV1` |
| 2 | 추천 작업을 접수한다. 웹은 0.5초마다 결과를 읽는다 | 코드 | `RecommendationJobService` |
| 3 | 말한 위치와, 이동이 힘든 사람이 있는지를 함께 묻는다 | gpt-5.4-mini 2번 | `RecommendationSearch`, `BodyCondition` |
| 4 | 문 닫은 곳을 빼고 후보 15곳을 찾는다 | 코드, bge-m3와 리랭커 | `VisitClosures`, `recommendation_search.py` |
| 5 | **조건을 나눈다.** 조건마다 역할(종류, 핵심, 꼭 필요, 수식어)을 붙인다 | gpt-6-luna 1번 | `GroupedReading` |
| 6 | **15곳을 5곳씩 나눠 동시에 읽고 등급을 매긴다.** 직접, 약함, 반대. 적지 않은 조건은 모름 | gpt-6-luna 최대 3번 | `GroupedReading` |
| 7 | 등급으로 점수와 순서를 정해 최대 3곳을 고른다 | 코드 | `SingleDecision` |
| 8 | 카드에 확인한 것, 못 한 것, 원문을 적는다 | 코드 | `SingleDecisionAnswer` |
| 9 | 0곳이면 "넓혀서 찾기", "비슷한 곳 보기" 단추를 준다 | 코드 | `SearchOptions` |

루나(gpt-6-luna)는 5번과 6번에서만 쓰는 모델이다. V3는 그 모델을 어떻게 나눠 부르고 답을 어떻게 쓰는지를 정한 방식이다. 이름만 `SingleDecision`이고 V3도 이 코드를 쓴다.

### 고르는 규칙 (`SingleDecision`)

- 뺀다: 말한 종류가 아닌 곳, 빼 달라고 한 종류, 핵심이나 꼭 필요한 조건이 반대인 곳.
- 핵심이 있으면 핵심 하나 이상이 직접이나 약함이어야 한다. 핵심이 없으면 꼭 필요한 조건으로 본다. 수식어만 있으면 수식어를 핵심으로 본다.
- 확인된 꼭 필요한 조건의 수, 점수, 검색 순위 차례로 세운다.
- 루나가 없는 문장 번호를 대거나, 다른 장소의 문장을 대거나, 한 조건에 등급을 둘 적으면 모름으로 본다.
- 종류가 장소 안에 있는지는 `place_containment` 표만 믿는다.

### 실패할 때

- 5번이나 6번 호출이 하나라도 실패하면 다시 묻지 않고 추천도 하지 않는다. 화면에는 판정하지 못했다는 말이 나온다.
- 하루 LLM 비용 한도는 $1.00이다. 넘으면 그날은 LLM을 부르지 않는다.

## 3. 꼭 봐야 할 코드

아래 차례로 읽는다. 자바 경로의 앞부분은 `Server/TravelMate/src/main/java/com/yollo/TravelMate/domain/conversation/`이다.

| 차례 | 파일 | 볼 것 |
|---|---|---|
| 1 | `service/RecommendationJobService.java` | `run`. 추천 하나의 전체 흐름 |
| 2 | `service/RecommendationFlows.java`, `service/DecisionMethod.java` | 설정으로 V3와 D를 고르는 곳 |
| 3 | `service/GroupedReading.java` | 루나를 1번 + 최대 3번 부르는 곳 |
| 4 | `service/SingleDecision.java` | 점수, 순서, 빼는 까닭 |
| 5 | `service/SingleDecisionAnswer.java` | 카드 문구 |
| 6 | `service/RecommendationEvidence.java` | 근거를 문장으로 나누고 번호를 붙이는 곳 |
| 7 | `service/RecommendationSearch.java` | 위치, 휴관, 검색 요청 |
| 8 | `service/SearchOptions.java` | 0곳일 때의 단추 |
| 9 | `service/LiliTurnContract.java`, `pipeline/LiliPrompts.java` | LLM 답의 형식과 지시문 연결 |
| 10 | `service/RecommendationAnswer.java` | 이전 방식(D). 0곳과 실패의 답은 V3도 여기 것을 쓴다 |

그 밖:

- 지시문: `Server/TravelMate/src/main/resources/conversation/prompts/v2-decision-conditions-system.txt`, `v2-decision-grades-system.txt`
- 장소 종류 표: `Server/TravelMate/src/main/resources/conversation/place-types-v2.json`
- 설정: `Server/TravelMate/src/main/resources/application.properties`
- 검색: `embedding-server/app/recommendation_search.py`, `embedding-server/app/contextual/candidate_selection.py`, `embedding-server/app/contextual/ranking.py`
- 웹: `Client/travel-mate-frontend/src/views/HomeView.vue`, `Client/travel-mate-frontend/src/conversation/contracts.js`, `Client/travel-mate-frontend/src/conversation/recommendation.js`
- 테스트: `Server/TravelMate/src/test/java/com/yollo/TravelMate/domain/conversation/service/SingleDecisionAnswerTest.java`

## 4. 띄우는 법

시험 DB(`travelmate-postgis-test`)와 모델 서버(`travelmate-embedding`) 컨테이너가 켜져 있어야 한다. `Server/TravelMate/.env`와 `.env.evaluation.json`도 필요하고, 둘 다 커밋하지 않는다.

```bash
bash Evaluation/tracks/search/app_check/run.sh
```

`http://localhost:5173`을 연다. 앱은 시험 DB의 사본을 쓰고 끄면 지운다. 질문하면 OpenAI 비용이 든다. D로 띄우려면 앞에 `CONVERSATION_DECISION=STAGED`를 붙인다.

| 설정 | 지금 | 뜻 |
|---|---|---|
| `CONVERSATION_DECISION` | `GROUPS_OF_5` | V3 |
| `CONVERSATION_BODY_CONDITION` | `true` | 이동이 힘든 사람이 있으면 다닐 수 있다고 적힌 곳만 찾음 |
| `SEARCH_QUERY_MODE` | `ROUTED` | 두 번 찾기 꺼짐 |
| `OPENAI_CONTEXT_TOKENS` | 시험 환경 10240 | V3 시험은 32768로 했다. compose로 띄울 때는 꼭 준다. 기본값 0이면 LLM 호출이 막힌다 |
| `CONVERSATION_SUPPORT_CHECK`, `CONVERSATION_SKIP_MODIFIERS`, `CONVERSATION_PARTLY_CONFIRMED`, `CONVERSATION_UNCERTAIN_PLACES` | D 전용 | V3에서는 쓰지 않는다 |

## 5. 시험 결과

모두 Claude가 채점했고 사람이 다시 확인한 값이 아니다. 자세한 것은 `docs/graded-decision-v3/TEST.md`에 있다.

| 기준 | 목표 | V3 | |
|---|---|---|---|
| 이미 본 140개에서 직접 근거가 나온 질문 | 113 이상 | 117 | 넘음 |
| 새 질문 20개에서 쓸 만한 곳이 나온 질문 | 17 이상 | 11 | **못 넘음** |
| 새 질문 20개 중 빈손 | 2 이하 | 2 | 넘음 |
| 표시 없이 다른 종류가 나온 곳 | 0 | 0 | 넘음 |
| 근거가 직접 맞음 / 틀림 | 80% 이상 / 3% 이하 | 78.2% / 4.1% | **못 넘음** |
| 반대로 잘못 뺀 곳 | 3 이하 | 18 | **못 넘음** |
| 결정 시간 중앙값 | 4초 이하 | 2.8초 | 넘음 |

| | 목표 | 등급을 맞댄 235건 |
|---|---|---|
| 재현율 A (추천할 수 있는 곳만) | 80% (±3) | 81.0% (47/58) |
| 재현율 B (전체) | 함께 적음 | 72.5% (103/142) |
| 정밀도 | 95% (±5) | 95.4% (103/108) |

- **목표를 이뤘다고 보지 않는다.** 이미 본 질문의 값이다. 화면에 나온 근거로 센 정밀도는 이미 본 질문 93.6%, 새 질문 82.6%(23건)다.
- 비용은 새 질문 하나에 약 $0.005였다(단추를 누른 것까지, $0.190 / 40번).

## 6. 알려진 문제

1. **검색이 근거를 못 찾는다.** 어려운 질문 24개에서 근거가 있는 223쌍 중 10쌍만 판단까지 갔다. 고치기를 시험해 37쌍으로 늘렸지만 원래 맞던 곳이 밀려나 껐다(`docs/evidence-recovery/RESULT.md`).
2. **D에 있던 "방문에 큰 불편" 주의가 V3 카드에는 없다.** 몸 상태를 말한 질문에서 특히 아쉽다. 몸 상태 질문을 V3로 끝까지 돌려 본 적도 없다.
3. V3는 핵심만 맞으면 **꼭 필요한 조건을 확인하지 못한 곳도 추천한다.** 카드 맨 위에 "꼭 확인하세요"라고 적는다.
4. 같은 질문을 다시 물으면 답이 달라질 수 있다. 새 질문 20개를 두 번 물었을 때 1등이 같은 것은 12개였다.
5. V3의 루나 호출에는 따로 정한 제한 시간이 없다. 공통 읽기 제한 240초까지 기다릴 수 있고, 웹은 180초에 멈춘다.
6. 카페, 식당, 전통시장은 자료가 없고 서울만 된다. 나머지는 `KNOWN_LIMITS.md`에 있다. 그 문서는 D를 쓰던 때의 기록이라 V3와 다른 곳이 있다.
7. 전체 서버 테스트에서 `PlanGenerationTest` 1개는 전부터 실패한다.

## 7. DB

2026-12-30에 센 수다.

| | 시험 DB (`travel_db_test`, `travel_search_after`) | 원본 DB |
|---|---|---|
| 장소 | 796 | 90 (미리보기 DB 449) |
| 검색용 글 조각 | 2,416 | 562 |
| 고른 후기 묶음 | 925 | 0 |
| `place_containment` | 17,582 | 없음 |
| `place_walkable` | 182 | 없음 |

- 원본에 넣는 순서는 `ORIGINAL_APPLY_REPORT.md`와 `Docker/original-apply/`에 있다. **이 절차는 V3 전에 만든 것이고 `place_containment`가 들어 있지 않다.** 표를 만드는 것은 `Docker/migrations/20261228_place_containment.sql`, 채우는 것은 `Docker/data-fixes/load_containment.py`다. 더한 뒤 연습부터 다시 해야 하고, 원본에 쓰려면 Vincent의 승인이 필요하다.
- `travel_search_ctrl`은 지우지 않는다. `travel_search_evidence`는 검색 고치기를 재려고 만든 사본이라 지워도 다시 만들 수 있다.

## 8. 다음에 할 일

1. V3로 앱을 띄워 몸 상태 질문, 위치 질문, 0곳일 때의 단추를 확인한다.
2. "방문에 큰 불편" 주의를 V3 카드에 넣을지 정한다.
3. 검색을 고친다. 지시서 초안은 `docs/evidence-recovery/WORK_ORDER_2.md`에 있고, 할지는 Vincent가 정한다.
4. 원본 적용 절차에 V3용 표를 더한다.

## 9. 지킬 것

- 후기 원문과 비밀값은 커밋하지 않는다. 원격 저장소는 공개다. `Evaluation/runs/`의 원본은 이 PC에만 있다.
- `backup/before-quote-rewrite-20261230` 브랜치는 후기 문구가 있어 푸시하지 않는다.
- 유료 시험, 푸시, 원본 DB 쓰기는 Vincent에게 먼저 묻는다.
- 서버 전체 테스트는 시험 DB 사본에 연결해 돌린다. `./gradlew test`만 치면 DB 연결에 실패한다.
- 처음 쓰는 질문 E01~E20은 검색을 고친 마지막 설정에 한 번만 쓴다.
