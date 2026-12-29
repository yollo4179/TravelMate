# 근거 확인 방법 비교

LLM이 "조건에 맞는다"고 고른 근거를 한 번 더 확인하는 네 가지 방법(A 리랭커 0.01, B 확인 없음, C 짧게 줄인 조건 + 리랭커, D 별도 LLM 판정)을 라벨로 비교한다. 앱은 A를 쓴다. D는 앱에도 `SecondJudgmentSupportCheck`로 있고 `CONVERSATION_SUPPORT_CHECK=SECOND_JUDGMENT`로만 켜진다(`SUPPORT_CHECK_FIXED58_REPORT.md`). 이 폴더의 코드는 앱과 따로 돈다. 결과는 `SUPPORT_CHECK_TRIAL_REPORT.md`에 있다.

`OPENAI_API_KEY=… python -m Evaluation.tracks.search.support_check.evaluate <자료 폴더> <tune|final> <비용 한도 달러> A B C D`

- 자료 폴더에 `items.jsonl`(조건과 근거 문장), `labels.json`(맞음/약함/틀림), `split.json`(질문별 tune/final)이 있어야 한다. 후기 원문이 들어 있어 커밋하지 않는다.
- 리랭커는 떠 있는 `travelmate-embedding`(127.0.0.1:8000)을 쓴다.
- `final`은 결과 파일이 있으면 다시 돌지 않는다. 2026-12-27에 이 자료의 확인용을 이미 썼으므로, 방법을 고치면 새 문제가 필요하다.
- 리랭커(A)와 확인 없음(B)은 1번, LLM을 부르는 C와 D는 3번 돈다.

## 새 문제 모으기

D를 고쳐 새 질문으로 다시 시험했고 불합격이라 앱은 A 그대로다. 결과는 `SUPPORT_CHECK_FINAL_TRIAL_REPORT.md`에 있다. 그 뒤 2026-12-28에 Vincent가 D로 바꾸기로 해서 지금 앱의 기본값은 D다(`DECISION_STAGE_PLAN.md`).

1. `python -m Evaluation.tracks.search.support_check.collect proxy <자료 폴더> <비용 한도 달러>`: 앱과 OpenAI 사이에 두고 판정의 입력과 답을 적는다. 설명 호출은 보내지 않는다.
2. `OPENAI_BASE_URL=http://127.0.0.1:18080/v1`로 `app_check/run.sh`를 띄우고 `fixed_search/ask.py`로 `queries.jsonl`을 묻는다.
3. `python -m Evaluation.tracks.search.support_check.collect items <자료 폴더>`: "충족" 조건을 모두 `new-items.jsonl`에 쓴다. 라벨을 고정할 때까지 앱 안의 A 결과는 보지 않는다.

## 작은 NLI 모델 (멈춤)

`hypothesis.py`와 `nli.py`는 근거 확인을 다국어 NLI 모델로 바꾸는 시험에 쓴 코드다. 2026-12-28에 멈췄고 앱에서는 쓰지 않는다. 잰 값은 `SUPPORT_CHECK_REPLACE_REPORT.md`에 있다.
