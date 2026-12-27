# 후기 적용 방식 비교

설정 파일에 적은 방식마다 같은 검색 코드로 질문을 보내고, LLM 없이 코드로 검사한다. 방식은 검색 DB, 후기를 붙이는 최소 유사도, 후보를 뽑는 방법으로 정한다. DB에는 쓰지 않는다.

```bash
DB_PASSWORD=... bash Evaluation/tracks/search/review_comparison/run.sh <development|final> Evaluation/runs/search/<실행 이름>
```

먼저 있어야 하는 것: 시험 DB 컨테이너(기본 포트 15433), `/embed`와 `/rerank`를 여는 검색 서버(`travelmate-embedding` 컨테이너와 같은 Docker 네트워크에서 `http://travelmate-embedding:8000`), 이미지 `travelmate-embedding:local`.

| 파일 | 하는 일 |
|---|---|
| `development.json`, `final.json` | 비교할 방식의 목록. `development`는 기준을 고를 때, `final`은 정한 뒤 확인할 때 쓴다 |
| `serve.py` | 방식마다 gRPC 포트를 하나씩 연다. 모델은 떠 있는 검색 서버를 HTTP로 쓴다. 리랭킹 시간을 `rerank-times.jsonl`에, 단계별 시간을 요청 ID와 함께 `stage-times.jsonl`에 남긴다. 컨테이너를 지우기 전에 로그를 `search.log`에 저장한다 |
| `model_server.py` | 모델 서버와의 연결을 다시 쓴다. 연결은 2초로 끊고 한 번만 다시 시도하며, 계산은 300초까지 기다린다 |
| `ReviewComparisonRunTest.java` | 개발용 20개, 또는 경험 30개·위치 12개·기존 질의 76개를 Spring 검색 코드로 보내 방식별 후보 전체를 쓴다 |
| `check_development.py` | 사실 질문의 정답 순위, 붙은 후기 수, 경험 질문의 상위 3곳을 `checks.json`에 쓴다 |
| `check_final.py` | 위치 해석, 범위 위반, 상위 3곳과 후보의 후기 있는 장소 수, 빠진 적용 전 후보, 1위가 바뀐 기존 질의, 리랭킹 시간을 `checks.json`에 쓴다 |
| `LocationParseRunTest.java` | **유료.** 위치 질문을 앱과 같은 코드로 나눈다. 결과 파일을 `REVIEW_COMPARISON_PARSES`로 주면 그 답으로 검색한다 |
| `judge.py`, `summarize_scores.py` | **유료(judge만).** `SCORING.md`의 규칙으로 채점하고 센다. 출력에는 후기 인용이 있어 git이 무시하는 `LocationReview/` 아래에 둔다 |
| `run.sh reasons`, `RecommendationReasonRunTest.java` | **키를 주면 유료.** 채택한 방식의 상위 5곳으로 앱의 추천(판정 후 설명)을 만든다. `REASON_RUN_QUESTIONS=DEVELOPMENT`는 기존 40개, `EVALUATION`은 새 30개다. 키가 없으면 상위 5곳만 쓴다. 출력은 `LocationReview/` 아래에 둔다 |
| `faithfulness.py` | **유료.** 추천 이유의 Faithfulness를 잰다. 판정 후 설명의 답은 사실 문장만 `RECOMMENDATION_SCORING.md`의 규칙으로, 그 전의 답은 대사 전체를 `FAITHFULNESS.md`의 규칙으로 잰다. `Evaluation/requirements/ragas.txt`가 필요하다 |
| `recommendation_score.py` | **유료.** `RECOMMENDATION_SCORING.md`의 규칙으로 바꾸기 전과 후의 Precision@3, 반대 근거가 있는데 맞다고 추천한 질문을 센다 |

위치 질문은 기본으로 LLM 대신 `location-v1.0.0/hand-written-parses.jsonl`(사람이 쓴 정답 형태의 답)을 쓴다. 그래서 여기서 나온 위치 해석 점수에는 **LLM이 말을 나누는 정확도가 들어 있지 않다.**
