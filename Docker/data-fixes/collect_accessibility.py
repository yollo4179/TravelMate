"""무장애 여행 정보를 받아 우리 장소와 contentId가 같은 것만 tour_accessibility_raw에 넣는다.

목록(1,000건씩)을 먼저 받아 겹치는 것만 상세를 부르므로 하루 한도(1,000번)를 넘지 않는다. 다시 실행하면 새로 받은 글로 바꾼다.
사용법: python collect_accessibility.py <컨테이너> <사용자> <장소 DB>   (.env의 KOR_WITH_SERVICE_KEY가 있어야 한다)
"""
import asyncio
import json
import subprocess
import sys
from datetime import datetime, timezone
from pathlib import Path

import httpx

API = "https://apis.data.go.kr/B551011/KorWithService2"
SEOUL = "11"
PAGE_SIZE = 1000
# 하루 한도(1,000번)와 따로, 짧은 동안 50번을 넘기면 429를 준다. 간격은 문서에 없어 시험해 보고 정했다.
CALL_INTERVAL_SECONDS = 1.5
RETRY_WAIT_SECONDS = 100
MAX_ATTEMPTS = 4
# 다른 일에 쓸 몫을 남긴다.
MIN_REMAINING = 100
ENV_FILE = Path(__file__).resolve().parents[2] / ".env"
COMMON = {"MobileOS": "ETC", "MobileApp": "TravelMate", "_type": "json"}


def service_key() -> str:
    lines = ENV_FILE.read_text(encoding="utf-8").splitlines()
    return next(line.split("=", 1)[1].strip() for line in lines if line.startswith("KOR_WITH_SERVICE_KEY="))


class AccessibilityApi:
    def __init__(self, client: httpx.AsyncClient, key: str) -> None:
        self.client = client
        self.key = key
        self.calls = 0
        self.remaining = PAGE_SIZE

    async def body(self, operation: str, **params: str | int) -> dict:
        if self.remaining < MIN_REMAINING:
            raise RuntimeError(f"남은 호출이 {self.remaining}번이라 멈춤")
        response = await self.answered(operation, params)
        self.remaining = int(response.headers.get("X-RateLimit-Remaining", self.remaining - 1))
        if response.status_code != httpx.codes.OK:
            raise RuntimeError(f"{operation}: HTTP {response.status_code}")
        answer = response.json()["response"]
        if answer["header"]["resultCode"] != "0000":
            raise RuntimeError(f"{operation}: {answer['header']}")
        return answer["body"]

    async def answered(self, operation: str, params: dict[str, str | int]) -> httpx.Response:
        for _ in range(MAX_ATTEMPTS):
            await asyncio.sleep(CALL_INTERVAL_SECONDS)
            response = await self.sent(operation, params)
            if response.status_code != httpx.codes.TOO_MANY_REQUESTS:
                return response
            await asyncio.sleep(RETRY_WAIT_SECONDS)
        return response

    async def sent(self, operation: str, params: dict[str, str | int]) -> httpx.Response:
        self.calls += 1
        # httpx 예외에는 키가 든 주소가 나오므로 상태만 알린다.
        try:
            return await self.client.get(f"{API}/{operation}", params={**COMMON, **params, "serviceKey": self.key})
        except httpx.HTTPError as error:
            raise RuntimeError(f"{operation}: {type(error).__name__}") from None


def items(body: dict) -> list[dict]:
    return body["items"]["item"] if body["items"] else []


async def listed(api: AccessibilityApi) -> list[dict]:
    first = await api.body("areaBasedList2", lDongRegnCd=SEOUL, numOfRows=PAGE_SIZE, pageNo=1)
    pages = range(2, (first["totalCount"] - 1) // PAGE_SIZE + 2)
    rest = [await api.body("areaBasedList2", lDongRegnCd=SEOUL, numOfRows=PAGE_SIZE, pageNo=page) for page in pages]
    return [item for body in [first, *rest] for item in items(body)]


async def fetched(api: AccessibilityApi, place: dict) -> dict | None:
    content_id = place["contentid"]
    detail = items(await api.body("detailWithTour2", contentId=content_id))
    if not detail:
        return None
    return {
        "tour_content_id": content_id,
        "raw_list": place,
        "raw_detail": detail[0],
        "source_url": f"{API}/detailWithTour2?contentId={content_id}",
        "fetched_at": datetime.now(timezone.utc).isoformat(),
    }


def psql(target: list[str], sql: str) -> str:
    container, user, database = target
    command = ["docker", "exec", "-i", container, "psql", "-v", "ON_ERROR_STOP=1", "-U", user, "-d", database, "-qAt"]
    return subprocess.run(command, input=sql, capture_output=True, text=True, encoding="utf-8", check=True).stdout


async def main(target: list[str]) -> None:
    ours = set(psql(target, "SELECT tour_content_id FROM places WHERE tour_content_id IS NOT NULL "
                            "UNION SELECT tour_content_id FROM place_merged_contents").split())
    async with httpx.AsyncClient(timeout=30) as client:
        api = AccessibilityApi(client, service_key())
        places = await listed(api)
        print(f"서울 목록 {len(places)}", flush=True)
        shared = [place for place in places if place["contentid"] in ours]
        rows = [row for place in shared if (row := await fetched(api, place))]
    document = json.dumps(rows, ensure_ascii=False)
    psql(target, f"""
        INSERT INTO tour_accessibility_raw
        SELECT * FROM jsonb_populate_recordset(NULL::tour_accessibility_raw, $rows${document}$rows$)
        ON CONFLICT (tour_content_id) DO UPDATE SET raw_list = EXCLUDED.raw_list, raw_detail = EXCLUDED.raw_detail,
            source_url = EXCLUDED.source_url, fetched_at = EXCLUDED.fetched_at;""")
    print(f"서울 목록 {len(places)}, 겹침 {len(shared)}, 저장 {len(rows)}, 호출 {api.calls}, 남은 호출 {api.remaining}")


if __name__ == "__main__":
    asyncio.run(main(sys.argv[1:4]))
