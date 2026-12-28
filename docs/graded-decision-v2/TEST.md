# 등급·점수 V2: 시험 방법

지시는 `GRADED_DECISION_V2_PLAN.md`가 먼저다. 여기에는 계획이 정하지 않은 것만 적는다. 결과를 보기 전에 커밋하고, 본 뒤에는 바꾸지 않는다.

## STEP_1. 실패 진단

**모집단** (2026-12-28, 표본을 뽑기 전에 셈). 지난 시험 첫 실행의 질문 170개(지난번과 같은 140, 새 질문 30)에서 단추를 누른 단계까지 모두 본다. `TypeMatch.DIFFERENT`와 응답에서 빠진 장소는 뺀다. 같은 (질문, 장소, 조건)이 두 단계에 나오면 앞의 것만 쓴다.

| UNKNOWN (모름) | DIRECT (직접) | WEAK (약함) | OPPOSED (반대) | 모두 |
|---|---|---|---|---|
| 1,817 | 671 | 501 | 27 | 3,016 |

응답에서 빠진 장소는 15곳이다(종류를 묻지 않음 8, 종류가 맞음 5, 종류가 다름 2). UNKNOWN으로 세지 않는다.

**표본.** 씨앗 `20261229`. 등급마다 정렬한 목록에서 `random.Random(씨앗).sample`로 UNKNOWN 100, DIRECT 40, WEAK 40, OPPOSED 27(전부)을 차례로 뽑고 같은 난수로 섞는다.

**채점.** 네 가지를 서로 다른 하위 작업이 한다. 어느 쪽에도 루나의 등급, 다른 채점, 지난 결과를 주지 않는다.

1. 조건 나누기: 170개 질문의 첫 단계와 단추 뒤 단계의 조건을 `CONDITION_RULES`(새 규칙)로 본다. 두 작업이 따로 보고, 다르면 등급을 모른 채 세 번째로 정한다. 표현만 다른 것은 오류가 아니다. 뜻이 바뀜, 두 바람을 합침, 빼야 할 동행을 붙임, 역할이 틀림이 오류다. 빠진 조건은 질문 단위로 적는다.
2. `sourceGrade`: 장소의 DB 자료 전체를 읽는다. 소개 글, 저장된 후기 전부, 이용 안내(`place_programs`), 무장애 정보, 방문 조건, 휴관·시설 중단 기록이다. 등급을 정하는 데 필요한 문장 번호를 모두 적는다.
3. `inputGrade`: 실제 루나에게 전달된 문장만 읽는다.
4. 문장 확인(`evidenceCitationAccuracy`): 2와 3을 고정한 뒤에 따로 한다. 한 건에 문장이 둘이면 합쳐서 본다.

2와 3이 다르면 필요한 문장이 전달됐는지 코드로 확인하고, 네 번째 작업이 두 이유와 그 확인을 읽고 `EVIDENCE_RETRIEVAL`, 의견 차이(맞춘 등급), `UNDETERMINED` 가운데 하나를 고른다. 필요한 문장이 모두 전달됐으면 의견 차이만 고를 수 있다.

**등급 기준.** 지난 채점 기준(`docs/graded-decision/RULES.md` 2번)에 계획의 GRADE_RULES를 더하고, 어긋나면 계획이 이긴다. 조건 자체가 잘못 나뉘었어도 등급은 적힌 조건 그대로 매긴다.

**대표 원인의 차례**

- `UnknownReason`: CONFLICTING_EVIDENCE, TEMPORAL_MISMATCH, TARGET_MISMATCH, INSUFFICIENT_EVIDENCE, COMMONSENSE_ONLY, NO_SOURCE_EVIDENCE. 해당하는 것 가운데 앞의 것이 대표다. `sourceGrade`를 매기는 작업이 고른다.
- 빈손: CANDIDATE_RETRIEVAL, CONDITION_SPLIT, CONTAINMENT_MISS, EVIDENCE_RETRIEVAL, EVIDENCE_DETECTION, GRADE_JUDGMENT, RECOMMENDATION_POLICY, NO_MATCHING_PLACE, UNDETERMINED. 앞의 것이 대표다(추천이 만들어지는 차례).

**RECOMMENDATION_POLICY.** 세 등급이 같은 긍정이고 역할이 CORE나 REQUIRED인데 그 장소가 추천되지 않은 건만 본다. 저장된 등급으로 결과를 다시 계산해 기록과 다르면 `RULE_VIOLATION`, 같고 `OPPOSED`, `CORE_UNKNOWN`, `REQUIRED_UNKNOWN`, `NO_REASON`, `EXCLUDED_TYPE`으로 빠졌으면 읽어 보고 정당한 제외가 아닐 때 `EXPECTED_POLICY_LIMITATION`이다. 다른 곳이 더 높아 밀린 `LOWER_RANKED`는 실패로 세지 않고 수만 적는다.

**신뢰구간.** 비율 R = Σw·y / Σw·x (y 분자, x 분모, w = 모집단 건수 / 표본 건수). 층마다 잔차 z = y − R·x의 분산으로 테일러 선형화 분산 `Σ N²(1 − n/N)s²/n ÷ (Σw·x)²`을 구하고(유한 모집단 보정 포함), 로짓으로 바꾼 정규 근사 95% 구간을 적는다. 분모에서 빠진 건은 x = y = 0으로 두고 w는 바꾸지 않는다. 실제 분모가 10건 미만이거나 비율이 0 또는 1이어서 분산이 0이면 구간 대신 까닭과 건수만 적는다. OPPOSED만으로 된 지표는 전부를 매기므로 표본 오차가 없다고 적는다.

**빈손 11개**(오류 NE4 제외): NC38, S05, NC30, NC07, G05, G10, G15, L04, L08, L09, L10. 종류를 말한 질문은 그 종류의 활성 장소를 모두 읽고, 말하지 않은 질문(NC38, NC30, NC07)은 STEP_2에서 모든 장소를 읽는 작업이 맞는 장소를 함께 적는다. 낱말로도 다시 찾는다.

**HUMAN_CHECK.** 표본에서 UNKNOWN 20, 나머지 10을 같은 씨앗으로 뽑아 섞는다. 지난 30건과 질문, 장소, 조건이 같은 건은 Vincent가 이미 답을 봤으므로 뽑기 전에 뺀다.

## STEP_2. 포함 관계

- 읽는 자료: 활성 장소마다 검색 DB의 활성 청크 전부(소개 글과 후기). `contentHash`는 이 글 전부로 계산한다.
- 종류: `place-types-v2.json`에서 INSIDE_OK인 종류. 장소 자체가 그 종류이면(이름, 분류) 이 표에 넣지 않는다. USAGE에서 ITSELF가 먼저다.
- 두 작업이 다르거나 근거 문장이 원문에 없으면 다시 읽는다. FOUND의 근거가 두 작업에서 다른 문장이어도 상태가 같으면 같은 답이다.
- 무작위 30건 확인과 REPLAY_CHECK의 씨앗도 `20261229`다.
- 문장이 운영을 멈춘 시설을 말해도 "안에 있다"는 사실은 같다. 지금 쓸 수 있는지는 전처럼 휴관 기록이 정한다.

## 계획을 읽는 방법으로 고른 것

- "첫 실행"은 단추를 누른 뒤의 단계도 넣는다. 지난 시험의 집계와 같다.
- 조건 나누기의 옳고 그름은 새 `CONDITION_RULES`로 본다. 무엇을 고쳐야 하는지를 찾는 진단이기 때문이다. 그래서 지난 지시문으로는 맞던 조건도 오류로 셀 수 있다.
- 장소의 "DB 자료 전체"에는 지금 루나에게 전달하지 않는 이용 안내와 무장애 정보도 넣고, 무엇이 빠져 생긴 차이인지 나눠 적는다.
