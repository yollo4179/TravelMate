# 원본에 적용하고 되돌리기

**원본에는 주인이 승인한 뒤에만 쓴다.** 연습과 원본은 같은 스크립트를 쓰고 대상 파일만 다르다(`rehearsal/target.sh`, `original.target.sh`).
적용과 되돌리기는 시작할 때 바꿀 컨테이너와 DB 이름을 직접 적어야 진행된다. 틀리면 아무것도 바꾸지 않고 멈춘다.

**2026-12-27의 마지막 연습 이미지는 쓸 수 없다.** 2026-12-28에 본추천 규칙과 위치 규칙의 코드가 바뀌었다. 적용하기 전에 새 커밋으로 이미지를 만들고 2번 연습을 다시 한다.

## 1. 자료 만들기 (장소나 후기가 늘 때마다 다시)

1. 새 장소와 후기를 시험 DB(`travel_db_test`, `travel_search_after`)에 넣고 확인을 끝낸다.
2. `migrate-places.sh`에 없는 새 SQL을 썼으면 그 파일에 더한다. `init`에 새 파일을 끼웠으면 `target.sh`의 `make_init_files`에도 더한다.
3. 저장소 밖의 빈 폴더를 준다. 후기 원문이 들어 있어 커밋하지 않는다.
   `bash Docker/original-apply/export-data.sh C:/SSAFY/TravelMate-backups/<날짜>-apply-data`
   넣을 표의 목록은 `data-tables.txt`다. 표가 없거나 비어 있거나, 쓰는 장소와 검색할 수 있는 장소가 다르면 실패한다. 적용한 뒤 맞춰 볼 수는 `expected-counts.txt`에 함께 적힌다.
4. 그 자료로 2번 연습을 다시 한다.

## 2. 복사본에서 연습

`REHEARSAL_DIR`(저장소 밖)의 `new/`에 적용할 커밋을, `old/`에 적용 전 커밋을 `git archive`로 풀고 이미지 `travelmate-{server,embedding}`의 `rehearsal`, `rehearsal-old`를 만든다.

```
export REHEARSAL_DIR=... BACKUP_DIR=<원본 백업> REHEARSAL_PROJECT=<쓴 적 없는 이름>
bash rehearsal/prepare.sh
bash apply.sh rehearsal/target.sh <자료 폴더> <빈 백업 폴더>
bash rehearsal/start.sh
bash rollback.sh rehearsal/target.sh server|databases $REHEARSAL_DIR/old [백업 폴더]
```

## 3. 원본에 적용 (승인 뒤)

1. 지금 이미지를 남긴다. 서버 이미지는 없으면 건너뛴다.
   `docker tag travelmate-embedding:local travelmate-embedding:before-apply`, `docker tag travelmate-server:local travelmate-server:before-apply`
2. 적용 전 커밋을 저장소 밖 폴더에 푼다. 되돌릴 때 쓴다. `Docker/build/stack/runtime.env`도 저장소 밖에 복사해 둔다.
3. `Docker/build/stack/runtime.env`에 `settings.env`의 값과 비밀값을 넣는다. LangSmith로 보내지 않도록 `runtime.env`의 `LANGSMITH_API_KEY`와
   저장소 `.env`의 `LANGCHAIN_API_KEY`를 **함께** 비운다. 한쪽만 비우면 `stack-up.sh`가 다시 채운다.
   확인: `bash check-settings.sh ../build/stack/runtime.env ../../.env` (값은 보이지 않는다)
4. 새 이미지를 먼저 준비한다. 서비스를 멈춘 채 만들면 그만큼 오래 멈춘다.
   연습에 쓴 커밋 뒤로 `Server`, `embedding-server`, `Docker`가 그대로면 연습한 이미지를 쓴다:
   `docker tag travelmate-server:final-rehearsal travelmate-server:local`, `docker tag travelmate-embedding:final-rehearsal travelmate-embedding:local`
   바뀌었으면 다시 만들고 2번 연습도 다시 한다(약 10분).
5. `bash apply.sh original.target.sh <자료 폴더> <저장소 밖의 빈 백업 폴더>`
   설정이 다르면 시작하지 않는다. 장소, 후기, 휴관 등의 수가 `expected-counts.txt`와 다르면 서버를 켜기 전에 멈춘다. 그때는 4번의 `databases`로 되돌린다.
6. `bash Docker/stack-up.sh`로 서버를 켜고 가입, 로그인, 추천, 일정을 확인한다. 이 스크립트의 끝까지는 원본에서 돌려 본 적이 없다.
   몸 상태도 확인한다: "임신한 아내랑 무리 없이"에 산(구룡산)이, 목발 질문에 물놀이장이 나오지 않아야 한다.

2026-12-27 복사본 연습에서 서비스를 멈춘 때부터 새 서버가 켜질 때까지 89초였다. 되돌리기는 서버만 39초, DB까지 36초였다.
원본은 GPU에 모델을 올리는 시간이 더 있다. 10분쯤 비워 둔다. 모든 사용자가 다시 로그인해야 한다.

`apply.sh`는 서비스를 멈추기 전에 다음을 보고 하나라도 틀리면 멈춘다: 자료 파일의 해시, 필요한 표가 있고 비어 있지 않은지(`check-data.sh`),
표를 만들 SQL이 있는지, 백업 폴더가 비었는지, 설정(`check-settings.sh`), 대상 이름, 지난번에 남긴 DB.

`CONVERSATION_BODY_CONDITION`(다닐 수 있는 곳만 추천)은 `place_walkable` 표가 없으면 몸 상태를 말한 질문의 추천이 실패한다.
장소가 늘면 자료를 만들기 전에 `Docker/data-fixes/select_walkable.py`를 다시 돌린다.

시험 DB와 구조가 같은지는 `describe.sh`를 두 DB에 돌려 `diff`로 본다. 자료가 같은지는 `snapshot.sh`로 본다. 둘 다 읽기만 한다.

원본에만 있던 장소 90곳은 지우지 않고 쓰지 않음(INACTIVE)으로 남는다.

## 4. 되돌리기

- 서버만: `bash rollback.sh original.target.sh server <적용 전 폴더>`. 자료는 남는다. 먼저 이것을 쓴다.
- DB까지: `bash rollback.sh original.target.sh databases <적용 전 폴더> <apply.sh의 백업 폴더>`. 자료 자체가 잘못됐을 때만 쓴다.
  적용 뒤에 생긴 사용자 자료는 `<DB 이름>_applied`에만 남는다. 적용 전 DB에는 옛 서버가 쓰는 표가 없어 옛 서버는 켜지 않는다.
- 되돌린 뒤 옛 `stack-up.sh`를 실행하지 않는다. 장소 알림을 새로 쌓는다. 설정은 복사해 둔 `runtime.env`로 되돌린다.
