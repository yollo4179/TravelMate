"""다닐 수 있다고 자료에 적힌 장소를 골라 place_walkable을 새로 채운다. 규칙은 ACCESSIBLE_RULES.md에 있다.

a) 무장애 정보는 접근로와 출입통로의 글을 아래 규칙으로 고른다.
b) 소개 글과 후기는 사람이 읽고 고른 문장을 walkable-decisions.json의 해시로 찾는다. 후기 원문은 저장소에 두지 않는다.
c) 다 도는 데 1시간이 넘는 코스(long_courses)는 다닐 수 있다고 적혀 있어도 뺀다.
d) 주로 물놀이, 놀이기구, 운동을 하러 가는 곳(strenuous_places)도 뺀다.
사용법: python select_walkable.py <컨테이너> <사용자> <장소 DB> <검색 DB>
"""
import hashlib
import json
import re
import subprocess
import sys
from collections import Counter
from datetime import datetime
from pathlib import Path
from zoneinfo import ZoneInfo

DECISIONS = json.loads((Path(__file__).parent / "walkable-decisions.json").read_text(encoding="utf-8"))
LEFT_OUT = ("conflicts", "long_courses", "strenuous_places")
CAN = re.compile(r"휠체어[^.]*(가능|쉬움|쉬운|손쉽|통과)|턱[이 ]*없|단차[가를는 ]*없|단차 없이|무단차|평탄|평지")
CANNOT = re.compile(r"어려|어렵|불가|가파|계단|턱이 있|단차 있|단차가 있|경사가 있|오르막|좁")
GROUND = re.compile(r"흙|돌|모래|잔디|박석|구간")
SENTENCE = re.compile(r"(?<=[.!?。])\s+|\n+")


def psql(container: str, user: str, database: str, sql: str) -> str:
    command = ["docker", "exec", "-i", container, "psql", "-v", "ON_ERROR_STOP=1", "-U", user, "-d", database, "-qAt"]
    return subprocess.run(command, input=sql, capture_output=True, text=True, encoding="utf-8", check=True).stdout


def cleaned(text: str) -> str:
    without_tags = re.sub(r"_무장애 편의(시설|정보)", "", re.sub(r"<br\s*/?>|\n", " ", text))
    return re.sub(r"\s+", " ", without_tags).strip()


def official_fact(route: str, passage: str) -> str | None:
    """다닐 수 있다고 적혀 있고 어렵다는 말이 어디에도 없을 때만 그 글을 준다. 바닥이 다르다는 말은 함께 보인다."""
    texts = [text for text in (cleaned(route), cleaned(passage)) if text]
    if any(CANNOT.search(text) for text in texts):
        return None
    fact = next((text for text in texts if CAN.search(text)), None)
    if fact is None:
        return None
    grounds = [text for text in texts if text != fact and GROUND.search(text)]
    return " / ".join([fact, *grounds])


def sentence(text: str, sha256: str) -> str | None:
    parts = (part.strip() for part in SENTENCE.split(text))
    return next((part for part in parts if hashlib.sha256(part.encode()).hexdigest() == sha256), None)


def official_rows(target: list[str]) -> list[dict]:
    lines = psql(*target, """
        SELECT json_build_object('place_id', p.id, 'route', t.raw_detail->>'route', 'exit', t.raw_detail->>'exit', 'source_url', t.source_url)
        FROM tour_accessibility_raw t JOIN places p USING (tour_content_id) WHERE p.status = 'ACTIVE' ORDER BY p.id""").splitlines()
    facts = ((row, official_fact(row["route"], row["exit"])) for row in map(json.loads, lines))
    return [{"place_id": row["place_id"], "basis": "OFFICIAL", "fact": fact, "source_url": row["source_url"]} for row, fact in facts if fact]


def text_row(place_db: list[str], search_db: list[str], decision: dict) -> dict:
    place_id = int(decision["place_id"])
    documents = {
        "DESCRIPTION": (place_db, f"SELECT json_build_object('text', description, 'url', NULL) FROM places WHERE id = {place_id}"),
        "REVIEW": (search_db, f"""SELECT json_build_object('text', c.chunk_text, 'url', s.document->'metadata'->>'source_url')
            FROM place_active_chunks JOIN retrieval_chunks c USING (chunk_id) JOIN retrieval_source_versions s USING (source_id, source_version)
            WHERE place_id = {place_id} AND s.document->>'source_type' = 'web_excerpt'"""),
    }
    database, sql = documents[decision["basis"]]
    found = ((sentence(row["text"], decision["sha256"]), row["url"]) for row in map(json.loads, psql(*database, sql).splitlines()))
    fact, url = next((fact, url) for fact, url in found if fact)
    return {"place_id": place_id, "basis": decision["basis"], "fact": fact, "source_url": url}


def main(container: str, user: str, place_database: str, search_database: str) -> None:
    place_db, search_db = [container, user, place_database], [container, user, search_database]
    left_out = {decision["place_id"] for reason in LEFT_OUT for decision in DECISIONS[reason]}
    official = [row for row in official_rows(place_db) if row["place_id"] not in left_out]
    known = {row["place_id"] for row in official} | left_out
    texts = [text_row(place_db, search_db, decision) for decision in DECISIONS["text_facts"] if decision["place_id"] not in known]
    today = datetime.now(ZoneInfo("Asia/Seoul")).date().isoformat()
    document = json.dumps([{**row, "checked_on": today} for row in official + texts], ensure_ascii=False)
    psql(*place_db, f"""BEGIN; DELETE FROM place_walkable;
        INSERT INTO place_walkable SELECT * FROM jsonb_populate_recordset(NULL::place_walkable, $rows${document}$rows$); COMMIT;""")
    print(dict(Counter(row["basis"] for row in official + texts)))


if __name__ == "__main__":
    main(*sys.argv[1:5])
