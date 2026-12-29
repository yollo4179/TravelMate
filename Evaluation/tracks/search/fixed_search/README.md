# 검색 문장을 고정한 전후 비교

앱을 그대로 띄우고 LLM 자리에만 프록시를 둔다. 검색, 판정 확인, 고르기는 앱 코드가 한다.

| LLM 호출 | 프록시가 하는 일 |
|---|---|
| 라우터 | `queries.jsonl`에 고정한 답을 준다. 고정한 답이 없는 새 질문은 한 번 실제로 묻고 저장해 다시 쓴다 |
| 위치 분석 | "위치 없음"을 준다(58개 모두 그랬다) |
| 판정 | 조건 문구만 고정한 것으로 묶고(새 질문은 묶지 않는다) 실제 LLM에 보낸다. 같은 입력이면 앞 답을 다시 쓴다 |
| 근거 확인(D를 켰을 때만) | 실제 LLM에 그대로 보낸다 |
| 조건 나누기, 반대 근거 찾기(새 구역을 켰을 때만) | 실제 LLM에 보낸다. 같은 입력이면 앞 답을 다시 쓴다 |
| 설명 | 빈 답을 준다. 앱은 원문 인용으로 이유를 보인다. 추천 장소는 바뀌지 않는다 |

1. 프록시: `python -I replay_proxy.py <queries.jsonl> <결과 폴더> <비용 상한 달러> <판정 저장 파일>`
2. 앱: `SEARCH_CONFIG=<검색 설정> OPENAI_BASE_URL=http://127.0.0.1:18080/v1 APP_CHECK_OUT=<결과 폴더>/app bash Evaluation/tracks/search/app_check/run.sh`
   - 후기 전: `fixed_search/before.json`(`travel_search_ctrl`), 후기 뒤: 기본값(`travel_search_after`)
   - 근거 확인 방법을 바꿔 비교할 때: 기본값은 `SECOND_JUDGMENT`다. 리랭커로 재려면 `CONVERSATION_SUPPORT_CHECK=RERANKER`를 앞에 붙인다. 확인 시간과 실패한 까닭은 관측 기록의 `SUPPORT_CHECK`에 있다
3. 질문: `APP_USER=… APP_PASSWORD=… python ask.py <queries.jsonl> <결과 폴더>/results.jsonl`
4. 비교: `python compare.py <앞 results.jsonl> <뒤 results.jsonl>`

- 두 실행에 같은 판정 저장 파일을 준다. 후보와 문장이 같은 질문은 판정도 같아져, 데이터가 바뀐 곳만 달라진다.
- 후보가 하나라도 바뀐 질문은 새로 판정한다. 이때 문장이 그대로인 장소의 판정도 가끔 뒤집힌다(2026-12-26 비교에서 462곳 가운데 16곳, 3.5%).
- 한 번 도는 데 판정 58번, 약 $0.3이 든다.
- 같은 사용자가 같은 질문을 다시 하면 앱이 라우터와 위치 분석의 답을 하루 동안 다시 쓴다. 흔들림을 재려면 실행 사이에 Redis의 `travel_mate:llm:repeated_question:*` 키를 지운다.

## "조건은 확인하지 못한 곳" 끄고 켠 비교

`partly-confirmed-v1.1.0`의 질문 88개를 같은 판정 저장 파일로 두 번 돌린다. 앱의 기본값이 켬이므로 첫 실행의 앱에만 `CONVERSATION_PARTLY_CONFIRMED=false`를 준다. 그다음 `python -X utf8 partly_confirmed.py <expected.jsonl> <끈 실행 폴더> <켠 실행 폴더> <표 파일>`로 비교한다.

필수·선호 판정은 `must-prefer-v1.0.0`의 질문을 돌린 폴더로 `python -X utf8 must_prefer.py <expected.jsonl> <실행 폴더> <표 파일>`을 돌려 채점한다.

## 확실하지 않은 곳을 켠 비교

앱에 `CONVERSATION_UNCERTAIN_PLACES=true`를 주고 저장된 128개 질문을 돌린 뒤 `python -X utf8 uncertain.py <queries.jsonl> <앞 실행 폴더> <뒤 실행 폴더> <채점표 파일>`로 견준다. 채점표에는 후기 원문이 들어가므로 커밋하지 않는다.

## 11~30위까지 판정해 보기

`bash deeper.sh <결과 폴더> <질문 ID, 쉼표로 이음> <비용 상한 달러> <판정 저장 파일>`

앱이 판정하는 10곳 다음의 11~30위도 앱의 판정과 근거 확인에 넣는다. 앞 실행의 판정 저장 파일을 복사해 주면 1~10위는 다시 부르지 않는다. 질문 하나에 약 $0.012가 든다.

## 몸 상태 질문의 추천 펼치기

`python -X utf8 body_condition.py <실행 폴더> <채점표 파일>`은 질문마다 추천한 곳과 근거 문장을 펼친다. 채점표에는 후기 원문이 들어가므로 커밋하지 않는다.
