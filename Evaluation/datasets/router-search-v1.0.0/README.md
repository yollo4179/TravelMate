# 라우터 검색 시험 질문 v1.0.0

`questions.jsonl` 60개. SHA-256 `4cd2570d67e9df5d9e35e24461ce9a1d648caba16a2b9945dcff91e17a4688a0`.

- `expected=SEARCH` 40개: 장소를 바라는 말. `WISH`(추천해 달라는 말이 없음) 14개, `SITUATION`(사정만 말함) 13개, `UNDERSPECIFIED`(위치나 종류가 없음) 13개.
- `expected=OTHER` 20개: `GREETING`, `CHAT`, `PLAN`, `SINGLE_PLACE`(한 장소에 대한 질문) 각 5개. 검색으로 보내지만 않으면 맞음이다.
- 문장과 정답은 Claude가 정했다. 고친 라우터 프롬프트를 쓰기 전에 만들어 고정했고 그 뒤로 바꾸지 않는다.
- 저장소의 다른 평가 질문 635개와 같은 문장은 없다.
- 합격 기준: 3번 모두 40개 중 38개 이상을 검색으로 보내고, 20개 중 검색으로 잘못 보낸 것이 1개 이하.
