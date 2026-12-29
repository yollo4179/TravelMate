# LiLi 라우터

대화 턴의 첫 LLM 호출은 페르소나 LiLi 자신이다. LiLi는 장소 근거 없이 즉시 대사·감정을 내고 분기와 검색어를 정한다.
검색과 계획은 그 뒤 서버가 실행하는 작업이며, 결과에는 LiLi의 별도 컷 대사가 붙는다.

```mermaid
flowchart TD
    USER[질문 + 의도 버튼 + 계획 조건 여부 + 작업 ID 여부 + 보이는 목록 개수] --> ROUTER[LiLi 라우터 lili_router_v1]
    ROUTER -->|CHAT / CLARIFY| REPLY[즉시 대사 + 선택지 2~3개는 CLARIFY만]
    ROUTER -->|SEARCH_PLACES| EXCL[서버: 순번 → 보이는 목록의 장소 ID → excludePlaceIds에 합침]
    EXCL --> RJOB[추천 작업 접수 → RECOMMENDATION_JOB]
    EXCL -->|목록 없음·범위 밖| ASK[LiLi 후속 대사로 되묻기]
    ROUTER -->|GENERATE_PLAN| PLAN[generate_plan 서버 실행 → PLANNING_JOB]
    ROUTER -->|GET_PLANNING_JOB| LOOKUP[서버가 메시지에서 job_id 추출 → get_planning_job]
    RJOB --> LOC[location_query_v1: 말한 기준 위치와 범위]
    LOC -->|위치를 말하지 않음| RETR[LiLi 검색어로 검색 1회]
    LOC -->|위치를 말함| NEAR[LocationSearchService: 원이나 구 안에서 검색 1회]
    LOC -->|위치가 필요함·이름이 여러 곳 등| GUIDE[고정 대사 + location 안내, LLM 없음]
    NEAR --> JUDGE
    RETR --> JUDGE[recommendation_judgment_v1: 상위 10곳을 조건마다 판정]
    JUDGE --> CHECK[SupportCheck: 근거가 조건을 말하는지 별도 LLM 호출로 확인]
    CHECK --> PICK[서버: 조건이 모두 확인된 곳만 0~3곳]
    PICK -->|1곳 이상| REC[recommendation_explanation_v2: 사실 문장]
    PICK -->|0곳| NONE[고정 대사 + 넓히기, 확인 안 된 곳 최대 3곳]
    PLAN --> DRAFT[draft_plan_v1: 일정 + 컷 2~4개]
    LOOKUP -->|접수·실행 중·완료| FIXED[라우터 컷 + 고정 상태 대사 또는 초안 컷]
    LOOKUP -->|실패| FOLLOW[lili_reply_v1 후속 대사: 사용자용 사유만]
```

## 규칙

- 라우터 Strict JSON 필드 순서: `branch → intent → search_query → exclude_positions → emotion → message → choices`. 결정을 먼저 쓰고 대사를 쓴다.
- 라우터 대사는 반응과 예고만 한다. 장소 사실을 말하지 않는다. 평가는 `router_line_no_place_facts` 의미 기준으로 따로 본다.
- 대화 턴에서는 사전 검색을 하지 않는다. 장소 근거는 추천 작업(`RECOMMENDATION_GENERATION` 단계)에서만 준비된다.
- `job_id`는 LLM 출력에 없다. 서버가 사용자 메시지에서 UUID를 정확히 하나 찾을 때만 조회하고, 0개·여러 개면 LiLi 후속 대사로 다시 묻는다.
  라우터 입력의 `jobIdProvided`가 같은 규칙(`PlanningJobReference`)으로 계산된다. false면 LiLi는 CLARIFY로 되물어야 한다.
- 제외 검색은 순번으로 처리한다.
  - 앱이 지금 보여 주는 추천 결과를 `displayedResult {resultId, placeIds}`로 화면 순서대로 보낸다.
  - LiLi는 1부터 시작하는 순번(`exclude_positions`)만 낸다.
  - 서버(`DisplayedPositions`)가 순번을 장소 ID로 바꾸고, 기존 `excludePlaceIds`에 합친다.
  - 목록이 없거나 순번이 범위를 벗어나면 검색하지 않고 되묻는다.
  - 새 검색 결과로 "첫 번째"를 추정하지 않는다. 변환 결과는 `EXCLUSION` 이벤트로 남는다.
- 후속 대사(`lili_reply_v1`)는 서버 코드 이름이나 원본 도구 데이터를 받지 않는다.
  - 받는 것은 `LiliServerCode`의 한국어 상황 설명과 사용자용 사유, 되물어야 하는지 여부(`askUser`)뿐이다.
  - 실패 안내에는 선택지를 붙이지 않는다.
- 작업 조회 결과가 접수·실행 중·완료면 후속 모델 호출 없이 응답한다. 라우터 컷 뒤에 고정 상태 대사(`lili-job-status-v1.json`)나 초안의 컷을 붙인다.
  실패일 때만 LiLi 후속 대사를 쓴다.
- 계획 작업의 실패 사유는 사용자에게 보이는 문구다. 토큰 예산 같은 내부 실패는 일반 안내 문구로 바꿔 저장한다.
  내부 원인은 생성 응답 본문, 후보 ID와 함께 `PLAN_DRAFT` 이벤트로 작업에 연결해 기록한다.
- 도구는 LiLi의 분기에 따라 서버가 실행한다(`TOOL_RESULT.initiator = LILI`). 모델이 도구 호출을 직접 내지 않는다.
- 페르소나는 `conversation/persona/lili-v1.txt` 한 곳에 있고 라우터·후속·추천·계획 프롬프트가 같은 파일을 쓴다.
- 추천은 **판정 후 설명**이다(`RecommendationAnswer`). LLM을 두 번 부른다. 추천할 곳이 없거나 쓸 이유가 없으면 설명은 부르지 않는다.
  - 리랭킹 상위 10곳의 근거를 문장으로 나눠 번호를 붙이고(`RecommendationEvidence`), 조건마다 맞는 문장과 반대되는 문장의 번호를 받는다.
  - 서버가 번호로 판정을 정한다(`RecommendationJudge`): 양쪽 문장이 다 있으면 엇갈림, 없는 번호나 다른 장소의 번호가 섞이면 그 판정을 버리고 근거 없음.
  - LLM이 충족이라고 해도 고른 문장이 조건과 관계없으면 근거 없음으로 바꾼다(`SupportCheck`). 별도 LLM 호출(`SecondJudgmentSupportCheck`)이 "맞음"이라고 한 것만 남긴다. 실패하거나 5초를 넘기거나 일부만 답하면 다시 확인하지 않고, 1차 판정이 모든 조건을 충족이라고 한 곳만 "확실하지 않음"으로 보인다.
시험 중인 다른 흐름(`CONVERSATION_DECISION=SINGLE_CALL`, 기본은 꺼짐)은 후보 15곳과 사용자의 말을 그대로 LLM 한 번에 주고 조건 나누기와 장소마다의 등급(직접, 약함, 모름, 반대)을 함께 받는다(`SingleDecision`). 종류 확인, 점수, 순서, 추천할 곳은 코드가 정하고 다시 판정하지 않는다. 추천할 곳이 없으면 `nextSearches`로 쓸 수 있는 다음 검색을 알린다(`SearchOptions`). 규칙은 `docs/graded-decision/RULES.md`에 있다. `GROUPS_OF_5`(기본은 꺼짐)는 조건을 먼저 나누고 5곳씩 함께 물어 같은 모양의 답을 만든다(`GroupedReading`). 그 뒤는 `SINGLE_CALL`과 같고, 달라진 등급 규칙은 `docs/graded-decision-v3/RULES.md`에 있다.
  - 말한 조건이 **모두 충족**된 장소만 원래 순위대로 최대 3곳 추천한다(`RecommendationSelection`). 모자라도 채우지 않는다. 위치만 말해 확인할 조건이 없으면 상위 3곳을 보여 준다.
  - 0곳이면 카드를 보내지 않고 `unconfirmed {items, placeNotes, line}`에 확인하지 못한 곳을 최대 3곳 담는다(일부 충족 → 엇갈림 → 근거 없음). 앱은 "다른 후보 더 보기"를 누를 때만 보여 주고 서버를 다시 부르지 않는다. 불충족은 담지 않는다. 0곳이면서 "조건이 딱 확인되지는 않은 곳" 구역이 나오면 그 구역의 안내를 `message`에 두고 구역의 `line`은 비운다.
  - 확인된 곳이 0곳일 때 그 구역의 남는 자리(합쳐서 최대 2곳)를, LLM은 모든 조건을 충족이라 했으나 리랭커를 통과하지 못한 곳으로 채우는 설정이 있다(`CONVERSATION_UNCERTAIN_PLACES`, 기본 켬). 필수 조건이 통과하지 못했으면 넣지 않고 반대 근거 거르기를 똑같이 거친다. 몸 상태를 말한 질문에는 채우지 않는다. 시험에서 틀린 문장이 10%를 넘었지만(`UNCERTAIN_PLACES_REPORT.md`) 빈손을 줄이려고 켰다(`TURN_ON_REPORT.md`).
  - 이동이 힘든 사람과 가는 질문이면 다닐 수 있다고 자료에 적힌 곳(`place_walkable`)에서만 찾는 설정이 있다(`CONVERSATION_BODY_CONDITION`, 기본 켬). 라우터 뒤에서 짧은 LLM 호출로 따로 묻고, 몸 상태를 뺀 나머지 바람만 판정에 넘긴다(`ACCESSIBLE_RULES.md`). 표시는 다른 사람과 간다고 할 때까지 대화에 이어진다. 이 질문에 추천 대신 누리집을 안내하고 "몸 상태는 빼고 찾아보기" 단추를 보이는 설정도 따로 있다(`CONVERSATION_BODY_GUIDE`, 기본 끔). 두 설정 모두 켜는 조건을 넘지 못했고(`ACCESSIBLE_FINAL_REPORT.md`), 앞의 것만 켜기로 했다(`TURN_ON_REPORT.md`).
  - `widerRadiusMeters`는 3곳을 채우지 못했고 넓히면 장소가 늘 때만 보낸다.
  - 사실 문장은 `placeNotes[{placeId, lines[{kind, text, citations}]}]`에 둔다(`RecommendationExplainer`). 조건을 가장 직접 말하는 근거가 첫 줄이고, 옮긴 문장이 조건을 빠뜨리면 원문 인용으로 바꾼다. 인용문은 서버가 번호로 원문에서 꺼낸다.
  - "확인하지 못했어요"는 서버가 쓴다. LLM이 엇갈림이나 불편을 빠뜨리면 서버가 원문으로 채운다.
  - 먼저 보여 주는 카드(`preview`)는 판정을 통과한 장소다.
  - "후기"는 블로그·리뷰·지도처럼 다녀온 사람이 글을 쓰는 사이트의 글에만 쓴다. 나머지는 "웹 글"이나 "장소 설명"이다(`RecommendationEvidence.Kind`).
  - 대화 문장은 결과의 수와 범위로 고른 고정 대사다(`RecommendationLines`). LLM이 함께 쓰는 `talk`는 쓰지 않는다.
  - 거리와 지역은 LLM이 판정하지 않는다(`AppliedConditions`). 판정에는 사용자의 원래 말을 넣고, 코드가 확인한 내용을 `appliedByServer`로 표시한다. LLM이 그래도 조건으로 적으면 서버가 그 판정을 버린다.
  - 판정을 받지 못하면 추천하지 않고 다시 말해 달라고 한다. 설명만 실패하면 원문 인용으로 이유를 알린다.
- 말로 한 위치는 `RecommendationSearch`가 처리한다. 앱은 `location {current, selectedPlaceId, kakaoPlaceId, radiusMeters}`를 이번 요청 본문에만 담고, 응답의 `location {status, applied, choices, widerRadiusMeters, kakaoAnchor}`를 보고 이어서 묻는다.
  - 기준 위치의 이름은 장소 DB의 이름과 별칭에서 먼저 찾고, 없으면 카카오 키워드 검색을 그때 부른다(`KakaoAnchorFinder`). 비슷한 이름은 후보로만 보이고 사용자가 골라야 쓴다. 카카오가 실패하거나 서울 밖이면 검색하지 않고 멈춘다.
  - 카카오에서 온 값은 말한 이름과 장소 ID만 저장한다. 거리와 후보 이름은 앱이 작업 결과를 읽을 때 카카오를 다시 불러 응답에만 채운다(`KakaoAnchorDetails`). Kafka 방식은 요청을 저장하므로 카카오 기준 위치를 쓰지 않는다.
  - "서울역"처럼 위치만 답하면 위치 분석이 앞 대화를 몰라 놓친다. 그때만 라우터의 검색어로 한 번 더 분석하고, 그래도 놓친 역 이름은 위치로 본다. "서울역 근처"라고 말했는데 놓치면 첫 말이라도 역 이름을 위치로 본다. 전체 지역을 찾는 것은 위치를 말하지 않았거나 "서울에서"처럼 시·도를 말했을 때뿐이다.
  - 끝난 추천은 `recommendation_jobs.request_payload`에 실제로 적용한 조건(`wanted`)을 남긴다. 좌표는 없다. 앱은 `location.previous {jobId, use}`로 앞 추천을 가리키고, 서버가 거기서 범위와 조건을 읽어 잇는다(`SearchFollowUps`).
    - "여기는 빼고 다른 데", "더 넓게 찾아줘"처럼 새 조건이 없는 말과 위치 허락·선택 뒤의 같은 질문은 라우터와 위치 분석을 다시 부르지 않는다. 판정과 설명만 부른다. 0곳이던 검색을 바뀐 것 없이 다시 물으면 앞 답을 그대로 쓴다.
    - "강남역 쪽은?"처럼 위치만 바꾸면 앞의 범위와 찾던 조건을 쓴다. 새 조건을 말하면 새로 분석한 값이 앞선다.
    - "더 넓게"는 사용자가 말한 것이므로 다음 단계 반경으로 찾는다. 서버가 스스로 넓히는 것은 아니다.
  - 장소를 찾는 갈래의 첫 대사는 `SEARCH_STARTED` 고정 문구다. LiLi의 대사는 위치를 확인하기 전에 쓰여 "서울역 쪽"처럼 틀린 말을 할 수 있어 스트리밍에서도 보내지 않는다(`SearchLineFilter`).
  - 카드의 소개와 방문 조건은 장소 DB에서 읽어 붙인다(`PlaceCardRepository`). 방문 조건은 공식 자료에 적힌 곳만 `place_visit_conditions`에 출처와 함께 넣는다. LLM 입력에는 들어가지 않는다. 공식 자료로 지금은 맞지 않다고 확인한 소개 문장은 `place_corrections`(`outdated_sentence`)에 넣으면 소개와 근거에서 모두 빠진다.
  - 서버는 범위를 스스로 넓히지 않는다. 넓히면 장소가 늘 때만 `widerRadiusMeters`를 주고, 사용자가 고르면 앱이 `radiusMeters`로 다시 보낸다.
  - 현재 좌표는 검색 서버(gRPC)까지만 간다. 로그, 실행 기록, DB, LLM 입력, 외부 URL에는 넣지 않는다(`CurrentLocationPrivacyTest`). 그래서 현재 위치에서 잰 거리는 저장하지 않고 앱이 계산하며, Kafka 전송 방식에서는 현재 위치 검색을 거절한다.
- 일정 초안 대사는 `dialogue: [{text, emotion}]` 컷 2~4개, 컷당 1~2문장이다. 장소·일정 정보는 카드(`items`/`data`)에 두고 대사에 나열하지 않는다.
- 계획 초안은 `plans.character_dialogue`(JSONB)에 컷을 저장한다. 응답의 `message`/`emotion`은 첫 컷이다.

## 선택과 실행 경로

- 라우팅 구현은 `ConversationRoutingModule.Version`(`SINGLE_LLM_V1`, `LILI_ROUTER_V1`)으로 고르고 `supports()`로 하나만 선택한다.
  설정 키: `travelmate.conversation.modules.routing` (`CONVERSATION_ROUTING_MODULE`, 평가 `EVAL_CONVERSATION_ROUTING_MODULE`).
- 분기 처리는 `LiliBranchHandler` 구현(`LiliReplyHandler`, `LiliSearchHandler`, `LiliPlanHandler`, `LiliJobHandler`) 중 `supports(branch)`가 맞는 하나다.
- 추천 작업은 `POST` 대화 턴 안에서 접수되고 `GET /api/v1/recommendation-jobs/{jobId}`로 결과를 받는다. 같은 사용자·멱등 키는 한 작업으로 합쳐진다.
- 예산 원장은 대화 턴과 같은 case·input hash·request를 이어받고, 배경 작업은 단계별 상한(`maxPlanGenerationCalls`, `maxRecommendationGenerationCalls`)을 따로 둔다. 추천 한 번은 위치 분석 1회(위치만 답했으면 2회), 판정과 설명 2회를 쓴다. 앞 조건을 그대로 이으면 판정과 설명 2회뿐이다. 하루 비용 상한은 [토큰 예산 문서](token-budget-and-execution-observations.md)에 있다.

## 평가

- 평가셋은 `conversation-smoke-v2`(10문항)다. 판정 범위는 [v2 설명](../../Evaluation/datasets/conversation-smoke-v2/README.md)에 있다. 채점은 `Evaluation/tracks/conversation/lili_score.py`.
- 제외 문항은 네 가지를 대조한다: 순번, 서버 변환 ID, 작업의 `searchCriteria.excludePlaceIds`, 작업 결과에 그 장소가 없는지.
- 계획 문항은 접수(`plan_job_accepted`)와 초안 완성(`plan_job_succeeded`, `plan_draft_retrieved`)을 따로 판정한다.
- 모든 LiLi 대사에서 내부 코드·용어를 찾는다. 추천 대사에서는 근거 원문이 없는 후보의 이름을 찾는다.
- 자동 검사: 라우터 관측·스키마, 분기, 검색어, 대화 턴 사전 검색 없음, 분기별 도구, 서버 실행, 도구 인자, 선택지는 CLARIFY만,
  추천 작업 완료·검색 1회·검색어 일치·컷 수·인용 원문 포함.
- 러너(`job_follow.py`)는 추천 작업을 2초 간격으로 최대 180초, 계획 생성 작업을 3초 간격으로 최대 240초 폴링한다. 모두 `runtime_read` 상한 안에서만 읽는다.
  계획이 성공하면 초안을 한 번 더 조회한다. 실패나 시간 초과는 완성으로 보지 않는다.
- 라우팅 경계 50문항 세트는 별도로 추가한다(미작성).
