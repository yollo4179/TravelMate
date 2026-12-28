GRADED_DECISION_V2_PLAN
등급·점수 구조의 문제를 진단하고 고친다. `GRADED_DECISION_V2_PLAN.md`로 저장하고 로컬 커밋한 뒤 시작해.
STEP_1~STEP_4까지 진행하고 멈춰서 보고해. SINGLE_CALL은 계속 꺼 둔다. 여기 없는 것은 지난 계획 그대로고, 어긋나면 이것이 이긴다.
0. NAMING (이름 규칙)

* 분류는 아래 영어 이름으로 쓰고, 보고서에는 옆에 한국어 뜻을 적어.
* 이미 코드에 있는 enum은 새로 만들지 말고 그대로 써.
   * ConditionGrade: DIRECT / WEAK / UNKNOWN / OPPOSED
   * DecisionRole: PLACE_TYPE / REQUIRED / CORE / MODIFIER
   * TypeMatch: ITSELF / INSIDE / SIMILAR / DIFFERENT
   * Outcome: 지금 SingleDecision에 있는 것
* 루나의 답은 지금처럼 D, W, A로 짧게 받고 코드가 바꾼다.
* 규칙 번호와 실패 원인을 루나에게 반환하도록 요구하지 마.
* 화면 문구는 한국어 그대로 둔다.

1. POLICY (내가 정한 것)

* EVIDENCE_FIRST: 추천 개수보다 근거가 먼저다. 상식 등급은 만들지 않는다.
* WARN_ON_UNKNOWN_REQUIRED: 추천 자격을 얻은 장소의 REQUIRED가 UNKNOWN이면 경고하고 추천한다.
* NO_EVIDENCE_NO_RECOMMENDATION: CORE가 없고 REQUIRED가 있다면 REQUIRED 중 하나 이상이 DIRECT 또는 WEAK여야 추천한다. REQUIRED가 모두 UNKNOWN이면 MODIFIER에 긍정 근거가 있어도 추천하지 않는다.
* SHOW_PARTIAL_CORE: CORE가 여러 개일 때 하나라도 DIRECT 또는 WEAK이면 추천한다. 종류가 다르거나 CORE, REQUIRED에 OPPOSED가 있으면 지금처럼 제외한다. UNKNOWN인 CORE는 카드에 확인하지 못했다고 적는다.
* USER_DECIDES_READING_MODE: 5곳씩 나눌지는 STEP_4 결과를 보고 내가 정한다.

OUT_OF_SCOPE

* SEND_ALL_REVIEWS
* CHANGE_BUTTON_ORDER
* CHANGE_ROUTER_MODEL
* APPLY_TO_ORIGINAL_DB

2. RULES (조건과 등급의 규칙)
아래 이름은 문서에서 규칙을 가리키는 이름이다. 코드 enum으로 만들지 마.
CONDITION_RULES

* DROP_COMPANION: 함께 갈 뿐인 사람은 뺀다. 하려는 일은 남긴다.
   * 친구와 수다 떨며 쇼핑 → CORE 쇼핑하기, CORE 수다 떨기
* KEEP_ACCESS_SUBJECT: 갈 수 있는 곳이 달라지는 대상은 남긴다.
   * 강아지와 산책 → CORE 산책하기, REQUIRED 강아지 동반 가능
   * 유모차, 휠체어, 어린아이 등의 접근 및 이용 조건도 유지한다.
* COMPANION_ONLY_IS_CORE: 장소 종류 말고 다른 바람이 없고 함께 가는 사람만 말했으면 그것을 CORE로 쓴다.
* ENTRY_TIME_IS_REQUIRED: 들어갈 시각과 여는 때는 REQUIRED. 주말에도 한적한 것처럼 바람의 일부인 때는 유지한다.
* KEEP_USER_MEANING: 사용자의 말을 다른 뜻으로 바꾸거나 넓히지 않는다.
* AVOIDANCE_IS_CORE: 지쳤다, 싫다처럼 이유나 피하고 싶은 것을 말했으면 그 바람을 CORE로 본다.
   * 사람 많은 데 지쳤어. 조용하고 무료인 박물관 → CORE 조용함, REQUIRED 무료

MODIFIER_RULES
코드에서 적용한다.

* PROMOTE_ONLY_IF_ALONE: CORE도 REQUIRED도 없을 때만 MODIFIER를 CORE로 올린다.
* CORE 없이 REQUIRED와 MODIFIER가 있을 때:
   * REQUIRED 중 하나 이상이 DIRECT 또는 WEAK여야 한다.
   * REQUIRED에 OPPOSED가 있으면 제외한다.
   * REQUIRED가 UNKNOWN인 나머지 조건은 경고한다.
   * MODIFIER가 UNKNOWN이면 제외하지 않고 카드에 확인하지 못했다고 적는다.
   * MODIFIER가 OPPOSED이면 추천에서 제외한다.
* CORE가 있는 질문의 MODIFIER 점수와 처리 방법은 기존대로 유지한다.

GRADE_RULES

* SAME_MEANING_IS_DIRECT: 표현이 달라도 의미가 같으면 DIRECT.
   * 숨통 트이는 → 시야가 넓게 열려 있다는 말.
* VIEW_BELONGS_TO_PLACE: 그곳에서 보이는 풍경은 그 장소에서 경험할 수 있는 내용으로 인정한다.
   * 웅장한 곳에 대한 질문에서 멀리 웅장한 산이 보인다는 문장 → WEAK.
   * 웅장한 건물 자체를 요청했는데 멀리 보이는 산의 이야기만 있다면 UNKNOWN.
   * 포함 관계를 판단할 때는 멀리 보이는 것을 포함 관계로 인정하지 않는다.
* MISSING_SUBJECT_IS_UNKNOWN: 빠지면 다른 조건이 되는 대상이 문장에 없으면 UNKNOWN.
   * 강아지 동반 가능에 산책 이야기만 있음 → UNKNOWN.
* 표현이나 핵심 낱말이 다르더라도 같은 의미라면 인정한다. 단어 일치 여부만으로 판단하지 않는다.

기존 GRADE_RULES와 반대 근거 판단 규칙 중 위 규칙과 충돌하지 않는 것은 유지한다.
STEP_1. FAILURE_DIAGNOSIS (실패 진단, 유료 호출 없음)
Evaluation에만 만들고 추천 코드에는 넣지 마.
채점 기준에 위 GRADE_RULES를 반영하고, 표본 추출 및 채점 전에 평가 기준과 계산 방법을 로컬 커밋해.
SAMPLE
지난 시험 첫 실행에서 TypeMatch가 DIFFERENT가 아닌 (질문, 장소, 조건) 조합만 사용한다. PLACE_TYPE은 제외한다.
응답 자체가 누락된 장소는 UNKNOWN으로 간주하지 말고 별도로 기록한다.
표본을 뽑기 전에 전체 모집단의 등급별 건수와 무작위 추출 씨앗 번호를 기록한다.

* UNKNOWN: 100건
* DIRECT: 40건
* WEAK: 40건
* OPPOSED: 전부 (30건 미만으로 예상)

모자라면 있는 만큼 뽑고 실제 추출 건수를 기록한다.
루나의 등급을 가리고 표본을 섞어서 분리된 하위 작업에서 채점한다.
GRADE_RECORD
한 건마다 다음 세 등급을 기록한다. 값은 모두 ConditionGrade를 사용한다.

* sourceGrade: 장소의 DB 자료 전체를 읽고 채점한 등급.
* inputGrade: 실제 루나에게 전달된 문장만 읽고 채점한 등급.
* predictedGrade: 루나가 실제 반환한 등급.

sourceGrade와 inputGrade는 가능한 한 서로의 채점 결과와 predictedGrade를 모르는 상태에서 독립적으로 채점한다.
각 채점의 근거를 기록한다. 다만 후기 원문을 커밋하지 않는다.
sourceGrade를 매길 때 그 등급을 정하는 데 필요한 문장을 모두 적는다. 긍정 근거뿐 아니라 반대 근거, 적용 범위, 시간, 예외 조건을 말하는 문장도 포함한다.
sourceGrade와 inputGrade가 다르면, 위에 적은 문장이 모두 루나에게 전달됐는지 코드로 확인한다.

* 필요한 문장이 하나라도 전달되지 않았고 그 때문에 등급이 달라졌으면 EVIDENCE_RETRIEVAL이다. 예: "동반 가능"은 전달되고 "야외에서만 이용 가능"은 전달되지 않음.
* 필요한 문장이 모두 전달됐으면 채점자 간 의견 차이다. predictedGrade를 가린 채 두 채점의 이유를 함께 읽고 등급을 맞춘 뒤 graderDisagreementCount에 기록한다.
* 누락 때문인지 채점 차이인지 확정할 수 없으면 UNDETERMINED로 남긴다.

FailureStage와 METRICS는 맞춘 뒤의 등급으로 계산한다.
조건 분류의 오류 여부는 원래 사용자 질문과 실제 분류된 조건·역할을 비교해 판단한다. 조건 자체가 누락된 경우는 질문 단위로 별도 기록한다.
enum FailureStage
한 건에 하나만 부여한다. 아래 순서에서 처음 맞는 것을 선택한다.

* CONDITION_SPLIT: 조건 분리, 의미 보존 또는 역할 분류 오류.
* EVIDENCE_RETRIEVAL: 등급을 정하는 데 필요한 DB 문장이 전달되지 않아 sourceGrade와 inputGrade가 달라진 경우. 단순한 채점자 간 의견 차이는 해당하지 않는다.
* EVIDENCE_DETECTION: inputGrade가 UNKNOWN이 아닌데 predictedGrade가 UNKNOWN.
* GRADE_JUDGMENT: predictedGrade가 UNKNOWN이 아니고 inputGrade와 다름.
* RECOMMENDATION_POLICY: 올바른 근거와 등급이 있는데 추천 정책 또는 구현 때문에 적절한 결과가 제외되거나 순위가 밀림.
* NONE: 실패가 아님.
* UNDETERMINED: 원인을 확정할 수 없음.

EVIDENCE_RETRIEVAL이면서 inputGrade와 predictedGrade도 다르면 alsoModelError=true를 함께 기록한다.
RECOMMENDATION_POLICY는 다음 두 상황을 구분해서 기록한다.

* RULE_VIOLATION: 정해진 추천·제외·정렬 규칙을 위반함.
* EXPECTED_POLICY_LIMITATION: 규칙대로 동작했지만 적절한 추천을 놓침.

확인된 필수 조건 우선 정렬처럼 의도된 정책에 따른 정상적인 순서나 실제로 근거가 부족해서 발생한 빈손은 무조건 실패로 간주하지 않는다.
enum UnknownReason
세 등급이 모두 UNKNOWN일 때만 사용한다.

* NO_SOURCE_EVIDENCE: 관련된 자료가 없음.
* TARGET_MISMATCH: 다른 장소나 대상의 이야기만 있음.
* TEMPORAL_MISMATCH: 다른 때의 이야기만 있음.
* INSUFFICIENT_EVIDENCE: 관련 자료는 있지만 조건을 뒷받침하기에 부족함.
* CONFLICTING_EVIDENCE: 서로 충돌하는 자료 때문에 기존 등급 규칙으로도 판단할 수 없음.
* COMMONSENSE_ONLY: 자료에는 없지만 상식으로만 짐작할 수 있음.

여러 원인이 해당하면 대표 원인 하나를 고르고 나머지는 보조 기록으로 남긴다. 대표 원인 결정 규칙은 채점 전에 고정한다.
정상적인 UNKNOWN과 잘못된 UNKNOWN을 구분한다. 상식은 기록에만 활용하고 추천에 사용하지 않는다.
EMPTY_RESULT_CHECK
이전 시험에서 오류를 제외한 빈손 11개를 질문 단위로 확인한다.

* CANDIDATE_RETRIEVAL: 적합한 장소가 DB에 있지만 후보에 없음.
* NO_MATCHING_PLACE: DB 전체에도 근거를 갖춘 적합한 장소가 없음.
* CONTAINMENT_MISS: 조건의 근거가 있는 장소가 후보에 있지만, 요청한 종류가 안에 있다는 것을 확인하지 못해 TypeMatch.DIFFERENT로 제외됨.
* 그 밖의 원인은 FailureStage로 기록한다.
* EXECUTION_ERROR는 빈손과 따로 센다.

DB 전체를 충분히 검토하지 못했다면 NO_MATCHING_PLACE라고 확정하지 말고 UNDETERMINED로 남긴다.
한 질문에 여러 원인이 있으면 모두 기록하고, 대표 원인을 정하는 순서는 채점 전에 고정한다.
빈손이 아닌 질문도 포함해, INSIDE_OK인 종류를 물은 모든 질문에서 CONTAINMENT_MISS인 장소 수를 별도로 센다. STEP_1의 표본은 TypeMatch.DIFFERENT를 제외하므로 표본만으로는 이 실패가 보이지 않는다. 이 수는 STEP_2의 표를 만든 뒤에 세도 된다.
METRICS (성능 측정)
측정 단위는 (질문, 장소, 조건) 하나다.
긍정 근거는 DIRECT 또는 WEAK, 반대 근거는 OPPOSED다.
1. evidenceRetrievalRecall (근거 검색 재현율)

* 분모: sourceGrade가 긍정인 건.
* 분자: 그중 inputGrade도 긍정인 건.

2. evidenceDetectionRecall (근거 발견 재현율)

* 분모: inputGrade가 긍정인 건.
* 분자: 그중 predictedGrade도 긍정인 건.

DIRECT와 WEAK 사이의 변화는 발견한 것으로 간주하고 gradeSwapCount에 별도로 기록한다.
sourceGrade와 inputGrade 사이의 DIRECT·WEAK 변화도 별도로 기록한다.
3. falseUnknownRate (모름 오판율)

* 분모: 채점한 UNKNOWN 표본 중 평가 가능한 건.
* 분자: 그중 inputGrade가 DIRECT, WEAK, OPPOSED인 건.

긍정 근거를 놓친 건과 반대 근거를 놓친 건을 나눠 기록한다.
4. evidencePrecision (근거 정확도)

* 분모: predictedGrade가 긍정인 건.
* 분자: 그중 inputGrade도 긍정인 건.

반대 근거는 1, 2, 4를 OPPOSED로 바꿔 별도로 계산한다.

* opposedRetrievalRecall
* opposedDetectionRecall
* opposedPrecision

5. evidenceCitationAccuracy (근거 문장 선택 정확도)

* 분모: 루나가 문장을 함께 반환한 건.
* 분자: 그중 선택한 문장이 그 조건을 루나가 준 등급과 같은 방향으로 실제로 뒷받침하는 건. DIRECT와 WEAK는 긍정, OPPOSED는 반대 방향이다.

DIRECT와 WEAK 중 어느 쪽인지 틀린 것은 여기서 세지 않는다. 그것은 gradeSwapCount에 기록한다.
등급이 맞더라도 선택한 문장이 잘못됐으면 근거 문장 선택 실패로 기록한다. 예: 산책로가 있다는 판단은 맞지만 분수를 설명하는 문장을 고름.
루나가 고른 문장을 보면 UNKNOWN이 아니라는 것이 드러난다. 따라서 sourceGrade와 inputGrade를 모두 매기고 고정한 뒤에 따로 확인한다.
SAMPLE_WEIGHT
예측 등급별 표본 추출 비율이 다르므로 1, 2, 4, 5 및 대응하는 OPPOSED 지표는 가중치를 적용한다.
weight = 해당 predictedGrade의 모집단 건수 / 해당 predictedGrade의 실제 표본 건수
가중 비율은 가중 분자의 합을 가중 분모의 합으로 나누어 계산한다.
falseUnknownRate는 UNKNOWN 표본만 사용하므로 가중치를 적용하지 않는다.
METRIC_REPORT
각 지표에 다음을 기록한다.

* 비율
* 실제 분자·분모 건수
* 가중 분자·분모
* 95% 신뢰구간
* 평가에서 제외된 건수

95% 신뢰구간은 등급별 층화 표본 추출과 가중치를 반영하는 통계적 방법으로 계산한다. 가능하면 유한 모집단 보정을 적용한다. 계산 방법은 시험 전에 고정한다.
실제 분모가 10건 미만이거나 신뢰구간을 신뢰성 있게 추정할 수 없는 경우에는 그 이유와 건수만 기록한다.
CONDITION_SPLIT과 UNDETERMINED를 해당 지표 분모에서 제외하고 건수를 따로 적는다. 검색 실패와 모델 판단 실패가 동시에 발생한 건은 모델 판단 지표에서도 누락하지 않는다.
이 결과를 BASELINE으로 보존한다. 개선 후 전체 성능 재평가는 다음 시험에서 같은 기준으로 진행한다.
STEP_2. PLACE_CONTAINMENT (포함 관계 미리 계산, 시험 DB에만)
INSIDE_OK인 종류만 장소별로 포함 여부를 계산해 저장한다.
enum ContainmentStatus

* FOUND: 안에 있다고 명시한 문장이 있음.
* NOT_CONFIRMED: 자료에서 확인되지 않음. 없다는 뜻이 아님.
* STATED_ABSENT: 없다고 명시되어 있음.

COLUMNS

* placeId
* placeType
* status
* evidenceText
* chunkId
* contentHash
* typeTableVersion
* checkedAt

요청마다 달라지는 문장 번호는 저장하지 않는다.
contentHash는 근거 문장이 아니라 그 장소의 자료 전체로 계산한다. NOT_CONFIRMED는 evidenceText와 chunkId를 비워 두고 contentHash는 저장한다. 나중에 소개 글이나 후기가 추가되면 다시 계산되게 하기 위해서다.
INVALID_EVIDENCE
다음은 FOUND의 근거로 인정하지 않는다.

* NEARBY
* PAST
* PLANNED
* NAME_ONLY
* VISIBLE_FROM

METHOD

* 유료 호출을 쓰지 않는다. 분리된 하위 작업 두 개가 서로의 답을 모르는 상태에서 동일한 자료를 각각 읽고 판단한다.
* 두 답이 다르면 세 번째로 자료를 읽고 정한다.
* 하위 작업마다 맡은 장소 목록과 전달한 글자 수를 기록하고, DB의 글자 수와 코드로 비교해 입력이 잘리지 않았는지 확인한다.
* 맡은 장소 수와 답이 온 장소 수를 비교한다. 입력이 잘리거나 답이 빠진 장소는 NOT_CONFIRMED로 확정하지 않고 다시 읽는다.
* 두 번 모두 NOT_CONFIRMED라도 관련 종류의 의미를 나타내는 낱말이 있으면 직접 확인한다.
* 낱말은 검토할 자료를 찾는 데만 사용한다. 낱말 자체를 FOUND의 근거로 사용하지 않는다. "강"처럼 다른 말에 자주 섞이는 낱말은 빼고 하천, 한강, 천변처럼 분명한 낱말을 쓴다.
* FOUND 또는 STATED_ABSENT의 evidenceText가 실제 원문에 존재하는지 코드로 확인한다. 검증되지 않은 근거를 저장하지 않는다.
* contentHash가 달라지면 그 장소를, typeTableVersion이 달라지면 정의가 바뀐 종류만 다시 계산한다. 이번에는 다시 계산할 대상을 찾아 목록으로 내는 기능까지만 만든다.

USAGE

* 장소 자체의 종류가 맞으면 ITSELF로 처리한다.
* 그렇지 않고 포함 관계 표가 FOUND이면 INSIDE로 처리한다.
* 종류 표에 있는 종류는 추천 요청마다 루나에게 inside를 묻지 않는다.
* 표에 없는 종류만 기존처럼 루나에게 직접 판단시킨다.
* NOT_CONFIRMED와 STATED_ABSENT는 추천에서 지금처럼 TypeMatch.DIFFERENT로 제외한다. 단, NOT_CONFIRMED를 존재하지 않는다는 사실로 표현하지 않는다.

CHECK

* 활성 장소 전체 수, 두 하위 작업이 각각 처리를 마친 장소 수, 다시 읽은 장소 수.
* 종류별 FOUND 건수.
* 무작위 30건의 포함 근거.
* 두 번의 판단이 다른 건수.
* 낱말 검색 때문에 재검토한 건수.
* 재검토 후 FOUND로 바뀐 건수.
* 나무 데크 산책길 질문의 포함 관계 탈락 여부.

REPLAY_CHECK (유료 호출 없음):
지난 시험에 저장된 등급은 그대로 두고 종류 판단만 새 표로 바꿔, INSIDE_OK인 종류를 물은 질문들의 추천을 다시 계산한다. 질문마다 다음을 기록한다.

* 바꾸기 전과 후의 추천 장소
* 0곳에서 추천이 생긴 질문
* INSIDE인 장소가 ITSELF인 장소보다 위에 나온 건수와 그 이유
* 새로 나온 장소가 질문에 맞는지 읽어 본 결과
* 재계산할 수 없는 장소 수. 지난 응답에서 누락돼 저장된 등급이 없는 장소는 UNKNOWN으로 처리하지 말고 여기에 따로 기록한다.

MISSING_DESCRIPTION:
정릉(신덕황후), 개운사, 인사동, 용마폭포공원의 소개 글이 루나에게 전달되지 않는 원인을 확인하고 수정해. 같은 문제가 있는 다른 장소도 확인한다.
수정 전후에 전달된 문장을 비교하여 문제가 해결됐는지 검증한다.
STEP_3. APPLY_RULES (규칙 적용)

* CONDITION_RULES와 GRADE_RULES를 프롬프트 및 규칙표에 적용한다.
* MODIFIER_RULES를 코드에 적용한다.
* 충돌하는 옛 문장은 삭제하거나 수정한다.
* 시험 질문과 겹치는 예시는 다른 소재로 바꾼다.
* 프롬프트 다듬기는 다듬기용 질문으로 최대 3번 진행하고 고정한다.
* 기존 점수표와 사용자 승인 정책은 임의로 변경하지 않는다.
* 수정한 규칙마다 관련 테스트를 작성한다.

STEP_4. READING_MODE_COMPARISON
두 방식을 비교하고 결과만 보고한다. 사용할 방식은 결정하지 않는다.
enum ReadingMode

* ALL_15: 15곳을 한 번에 읽음.
* GROUPS_OF_5: 5곳씩 3개를 동시에 읽음.

FIXED_INPUT
지난 시험의 140개에서 질문 20개를 무작위로 뽑는다. 씨앗 번호를 먼저 기록하고, 오류로 끝난 질문과 종류만 말한 질문은 뽑기 전에 제외한다. 등급이나 추천 결과를 보고 고르지 않는다.
새 질문 20개를 쓰지 않는 이유: 질문마다 근거가 있는 조합이 평균 3개뿐이라 두 방식의 차이를 알아보기 어렵다. 140개는 평균 8개다.
이 시험은 읽기 방식의 비교에만 사용한다. 이미 여러 번 쓴 질문이므로 새로운 질문에 대한 성능으로 해석하지 않는다. 그것은 이후 새 질문으로 따로 시험한다.
뽑은 20개의 다음 데이터를 고정한다.

* 사용자 질문
* 후보 장소와 검색 순위
* 장소별 근거 문장 및 순서
* 모델과 추론 설정
* STEP_3 규칙으로 만든 동일한 조건 목록

비교 도중 후보와 문장을 수정하지 않는다. 이전 입력 자료와 수정된 자료를 두 방식에 서로 다르게 제공하지 않는다.
MISSING_DESCRIPTION의 수정 효과는 STEP_2에서 별도로 확인한다.
RUN

* 두 방식에 동일한 조건과 근거를 제공한다.
* GROUPS_OF_5는 검색 순위 1~5위, 6~10위, 11~15위로 나눈다. 묶음 안의 순서도 검색 순위 그대로 둔다.
* 두 방식의 등급 프롬프트는 같은 것을 쓴다. 조건 분류 프롬프트와 등급 프롬프트는 STEP_3에서 고정한 규칙 문장을 그대로 나눠서 만들고, 새 규칙을 더하지 않는다.
* 한 묶음이 실패하면 다시 부르지 않고 그 실행을 오류로 기록한다.
* 각 방식으로 3회씩 실행한다.
* 두 방식의 실행 순서를 섞는다. 같은 질문의 같은 회차는 두 방식을 이어서 실행하고, 어느 쪽을 먼저 할지는 씨앗을 정해 무작위로 고른다. 한 방식을 모두 끝낸 뒤 다른 방식을 실행하지 않는다.
* 오류로 끝난 실행은 일치율 계산에서 빼고, 방식마다 성공률(성공한 실행 수 / 전체 시도 수)을 반드시 함께 보고한다.
* 조건 분류도 별도로 3회 실행하여 일치도를 측정한다.
* 조건 분류 일치도는 의미, 역할, 조건의 누락 및 추가를 기준으로 판단한다. 표현의 단순 차이는 오류로 보지 않는다.
* 동일한 점수표, 종류 판단, 필터링 및 정렬 코드를 사용한다.
* 루나 판단 외의 변수가 달라지지 않게 한다.

COMPARE

1. gradeAgreement

각 방식에서 1~2회, 1~3회, 2~3회 실행을 비교한다.
비교하는 두 등급이 모두 UNKNOWN인 건은 제외한다. 나머지 조합에서 등급이 같은 건수와 비율을 기록한다.

2. unknownFlipCount

세 실행 중 UNKNOWN과 다른 등급이 함께 나온 장소·조건 조합 수를 기록한다. 반대 근거가 나타났다 사라진 것도 구분해서 기록한다.

3. topOneAgreement

세 실행의 1위를 쌍별 비교한다.
한쪽만 추천이 없으면 불일치다. 양쪽 모두 빈손인 경우는 별도로 집계한다.

4. topThreeOverlap

추천 장소 ID의 교집합 수를 합집합 수로 나눈다.
추천이 1~2곳이어도 같은 방식으로 계산한다. 양쪽 모두 빈손이면 중복률 계산에서 제외하고 별도 집계한다.

5. evidenceFoundShare

두 방식의 전체 6회 실행 중 한 번이라도 올바른 근거가 발견된 장소·조건 조합을 공통 분모로 사용한다.
각 실행에서 해당 조합을 올바르게 발견한 비율을 기록한다. 등급의 방향이 맞고 선택한 문장도 그 조건을 뒷받침해야 올바른 발견이다.
이 지표는 evidenceDetectionRecall과 구분한다.

* evidenceFoundShare의 분모: 6회 실행 중 한 번이라도 올바르게 발견된 조합. 여섯 번 모두 놓친 근거는 잡히지 않는다.
* evidenceDetectionRecall의 분모: 전달된 문장에 긍정 근거가 있는 조합(inputGrade가 긍정인 건).

아래 gradeAccuracy에서 매긴 inputGrade를 사용해 방식별 evidenceDetectionRecall도 함께 계산한다.

6. gradeAccuracy

방식과 예측 등급을 가린 상태에서 동일한 입력의 근거를 독립적으로 채점한다.
DIRECT, WEAK, OPPOSED 각각의 맞음과 틀림, UNKNOWN 오판을 구분한다. 동일한 입력에 대해서는 동일한 채점 기준을 두 방식에 적용한다.

7. omittedPlaceCount

응답에서 누락된 장소 수를 집계한다. UNKNOWN으로 올바르게 반환한 것과 구분한다.

8. latencyMedian / latencyP95 / latencyMax

* 조건이 고정된 상태의 등급 판단 시간과 실제 전체 결정 시간을 구분한다.
* GROUPS_OF_5의 전체 시간은 조건 분류 시간, 가장 늦게 완료된 묶음의 시간, 병합·정렬 시간을 포함한다.
* ALL_15는 기존처럼 조건까지 한 번에 처리하는 SINGLE_CALL의 전체 시간도 별도로 측정한다.

9. costPerQuestion

조건 분류, 등급 판단, 실제 유료 재시도 및 실패 비용을 포함한다.

10. evidenceCitationAccuracy

METRICS의 5번과 같은 기준으로 방식별로 계산한다. STEP_4는 표본을 등급별로 뽑은 것이 아니므로 가중치는 쓰지 않는다.

11. partialCoreCount

CORE가 2개 이상인 질문에서, 추천된 장소 수와 그중 CORE가 하나라도 UNKNOWN인 장소 수를 기록한다. 어느 CORE가 확인되고 어느 것이 UNKNOWN인지도 적는다. 정책은 바꾸지 않고 기록만 한다.
모든 계산 기준과 빈손·누락·오류 처리 규칙은 실행 결과를 보기 전에 고정한다.
HUMAN_CHECK (내가 직접 매길 30건)
STEP_1 표본에서 UNKNOWN 20건, 나머지 등급 10건을 추출한다.

* 표본 순서를 무작위로 섞는다.
* 사용자 질문, 장소, 조건, 실제 전달된 문장을 보여준다.
* 루나의 등급, 채점 결과, 등급별 표본 구분을 가린다.
* 내가 채점 결과를 보내기 전에 정답과 정답 파일 위치를 공개하지 않는다.
* 보고서에서도 해당 30건의 정답을 가린다.

이 시험은 전달된 문장을 기준으로 한 inputGrade의 채점 신뢰성을 확인하는 용도로 사용한다.
CONSTRAINTS (제약)

* MAX_PAID_COST = $0.6.
* STEP_1과 STEP_2는 유료 호출을 쓰지 않는다.
* 유료 작업 전에 프롬프트 다듬기와 STEP_4의 예상 호출 수와 토큰 수, 예상 비용을 산정한다.
* 비용 한도를 초과할 것으로 예상하면 실행하지 말고 알려준다.
* 유료 호출 실패 비용도 누적 비용에 포함한다.
* FREEZE_BEFORE_RESULT: 평가 기준, 표본, 계산법, 지표는 결과를 보기 전에 로컬 커밋하고 결과를 본 뒤 변경하지 않는다.
* 원본 DB 적용, 푸시, main 변경 금지.
* 후기 원문, 비밀값, HUMAN_CHECK 표와 정답은 커밋하지 않는다.
* 옛 단계 코드는 삭제하지 않는다.
* Docker Desktop은 직접 켜거나 끄지 않는다.
* SINGLE_CALL을 활성화하지 않는다.
* STEP_4가 끝나면 멈춘다. 전체 성능 재시험과 읽기 방식의 최종 선택은 내 승인 이후 진행한다.

REPORT
다음 순서로 보고한다.

1. SUMMARY: 적용 범위, 작업 상태, 유료 비용, 주요 결과.
2. FAILURE_DIAGNOSIS: FailureStage별 건수, UnknownReason별 건수, 가중치 및 METRICS.
3. PLACE_CONTAINMENT: 종류별 결과, 근거 검증, REPLAY_CHECK, MISSING_DESCRIPTION 수정 결과.
4. READING_MODE_COMPARISON: ALL_15와 GROUPS_OF_5 비교표와 방식별 성공률.
5. HUMAN_CHECK: 정답이 가려진 30건.
6. DECISION_REQUIRED: 내가 결정해야 하는 사항.

시험 결과를 보고 임의로 정책을 추가하거나 변경하지 말고, 원인과 측정 결과를 바탕으로 개선 방향만 제안해.
