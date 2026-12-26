# 근거 확인 방법 비교

LLM이 "조건에 맞는다"고 고른 근거를 한 번 더 확인하는 네 가지 방법(A 리랭커 0.01, B 확인 없음, C 짧게 줄인 조건 + 리랭커, D 별도 LLM 판정)을 라벨로 비교한다. 앱은 A를 쓰고, 이 코드는 앱에 연결되어 있지 않다. 결과는 `SUPPORT_CHECK_TRIAL_REPORT.md`에 있다.

`OPENAI_API_KEY=… python -m Evaluation.tracks.search.support_check.evaluate <자료 폴더> <tune|final> <비용 한도 달러> A B C D`

- 자료 폴더에 `items.jsonl`(조건과 근거 문장), `labels.json`(맞음/약함/틀림), `split.json`(질문별 tune/final)이 있어야 한다. 후기 원문이 들어 있어 커밋하지 않는다.
- 리랭커는 떠 있는 `travelmate-embedding`(127.0.0.1:8000)을 쓴다.
- `final`은 결과 파일이 있으면 다시 돌지 않는다. 2026-12-27에 이 자료의 확인용을 이미 썼으므로, 방법을 고치면 새 문제가 필요하다.
