"""장소 안에 어떤 종류의 곳이 있는지 읽고 정한 답(containment-decisions.json)을 place_containment에 채우고, 다시 읽을 곳을 찾는다.

답에는 근거가 있는 글의 번호와 위치, 해시만 있다. 후기 원문은 저장소에 두지 않고 채울 때 검색 DB에서 꺼내 맞대 본다.
사용법: python load_containment.py <load|stale> <컨테이너> <사용자> <장소 DB> <검색 DB>
  load   답을 새로 채운다. 읽은 뒤에 글이 바뀐 장소는 채우지 않고 알린다
  stale  다시 읽을 (장소, 종류)를 JSON 줄로 낸다. 글이 바뀌면 그 장소, 종류의 정의가 바뀌면 그 종류만이다
"""
import hashlib
import json
import re
import sys
from collections import Counter
from enum import StrEnum
from pathlib import Path

from select_walkable import psql

HERE = Path(__file__).parent
RESOURCES = HERE.parents[1] / "Server/TravelMate/src/main/resources"
DECISIONS = HERE / "containment-decisions.json"
VERSION_LENGTH = 12
NAME_QUALIFIER = re.compile(r"\s*(\([^)]*\)|\[[^\]]*\])\s*$")


class Command(StrEnum):
    LOAD = "load"
    STALE = "stale"


class Status(StrEnum):
    FOUND = "FOUND"
    NOT_CONFIRMED = "NOT_CONFIRMED"
    STATED_ABSENT = "STATED_ABSENT"


class Reason(StrEnum):
    CONTENT_CHANGED = "CONTENT_CHANGED"
    TYPE_CHANGED = "TYPE_CHANGED"
    NOT_READ = "NOT_READ"


def sha256(text: str) -> str:
    return hashlib.sha256(text.encode()).hexdigest()


def content_hash(chunks: dict[str, str]) -> str:
    """근거 문장이 아니라 그 장소의 활성 글 전부로 만든다. 확인되지 않은 종류도 새 글이 오면 다시 읽어야 한다."""
    return sha256(json.dumps(sorted(chunks.items()), ensure_ascii=False))


def type_version(place_type: dict) -> str:
    """비슷한 종류는 포함 관계와 상관없어 뺀다."""
    definition = {key: value for key, value in place_type.items() if key != "similar"}
    return sha256(json.dumps(definition, ensure_ascii=False, sort_keys=True))[:VERSION_LENGTH]


class PlaceTypes:
    """서버의 PlaceTypes와 같은 표와 규칙으로 장소 자체의 종류를 정한다."""

    def __init__(self) -> None:
        table = json.loads((RESOURCES / "conversation/place-types-v2.json").read_text(encoding="utf-8"))
        levels = json.loads((RESOURCES / "tourapi/lcls-systm-codes.json").read_text(encoding="utf-8")).values()
        self.inside_ok = [each for each in table["types"] if each.get("presence") == "INSIDE_OK"]
        self.versions = {each["id"]: type_version(each) for each in self.inside_ok}
        self.corrections = {each["name"]: each["types"] for each in table["corrections"]}
        self.categories = {
            each["id"]: {name for level in levels for code, name in level.items() if code.startswith(tuple(each["tourApiCodes"]))}
            for each in self.inside_ok if each["tourApiCodes"]
        }

    def is_itself(self, place_type: dict, name: str, category: str | None) -> bool:
        if name in self.corrections:
            return place_type["id"] in self.corrections[name]
        if category in self.categories.get(place_type["id"], ()):
            return True
        plain = NAME_QUALIFIER.sub("", name)
        return plain.endswith(tuple(place_type["nameEndings"])) and not plain.endswith(tuple(place_type.get("otherEndings", ())))

    def to_read(self, place: dict) -> list[str]:
        return [each["id"] for each in self.inside_ok if not self.is_itself(each, place["name"], place["category"])]


def rows(database: list[str], sql: str) -> list[dict]:
    return [json.loads(line) for line in psql(*database, sql).splitlines()]


def read_chunks(search_db: list[str]) -> dict[int, dict[str, str]]:
    chunks: dict[int, dict[str, str]] = {}
    for row in rows(search_db, """SELECT json_build_object('place', place_id, 'chunk', chunk_id, 'text', chunk_text)
            FROM place_active_chunks JOIN retrieval_chunks USING (chunk_id)"""):
        chunks.setdefault(row["place"], {})[row["chunk"]] = row["text"]
    return chunks


def read_places(place_db: list[str]) -> list[dict]:
    return rows(place_db, """SELECT json_build_object('id', id, 'name', name, 'category', source_category)
        FROM places WHERE status = 'ACTIVE' ORDER BY id""")


def evidence(chunks: dict[str, str], decision: dict) -> str:
    text = chunks[decision["chunkId"]][decision["start"]:decision["start"] + decision["length"]]
    if sha256(text) != decision["sha256"]:
        raise ValueError(f"근거가 원문과 다릅니다: {decision['placeId']} {decision['placeType']}")
    return text


def stale(places: list[dict], chunks: dict[int, dict[str, str]], types: PlaceTypes, saved: dict[tuple[int, str], dict]) -> list[dict]:
    def reason(place: dict, place_type: str) -> Reason | None:
        row = saved.get((place["id"], place_type))
        if row is None:
            return Reason.NOT_READ
        if row["content_hash"] != content_hash(chunks.get(place["id"], {})):
            return Reason.CONTENT_CHANGED
        return Reason.TYPE_CHANGED if row["version"] != types.versions[place_type] else None

    checked = ((place["id"], place_type, reason(place, place_type)) for place in places for place_type in types.to_read(place))
    return [{"placeId": place, "placeType": place_type, "reason": why} for place, place_type, why in checked if why]


def load(places: list[dict], chunks: dict[int, dict[str, str]], types: PlaceTypes, answers: dict) -> tuple[list[dict], list[int]]:
    decided = {(each["placeId"], each["placeType"]): each for each in answers["decisions"]}
    unchanged = [place for place in places if answers["contentHashes"].get(str(place["id"])) == content_hash(chunks.get(place["id"], {}))]
    loaded = []
    for place in unchanged:
        for place_type in types.to_read(place):
            if answers["typeVersions"].get(place_type) != types.versions[place_type]:
                continue
            decision = decided.get((place["id"], place_type))
            loaded.append({
                "place_id": place["id"], "place_type": place_type, "status": decision["status"] if decision else Status.NOT_CONFIRMED,
                "evidence_text": evidence(chunks[place["id"]], decision) if decision else None,
                "chunk_id": decision["chunkId"] if decision else None,
                "content_hash": answers["contentHashes"][str(place["id"])], "type_table_version": types.versions[place_type],
                "checked_at": answers["checkedAt"],
            })
    kept = {place["id"] for place in unchanged}
    return loaded, [place["id"] for place in places if place["id"] not in kept]


def main(command: Command, container: str, user: str, place_database: str, search_database: str) -> None:
    place_db, search_db = [container, user, place_database], [container, user, search_database]
    places, chunks, types = read_places(place_db), read_chunks(search_db), PlaceTypes()
    if command is Command.STALE:
        saved = {(row["place"], row["type"]): row for row in rows(place_db, """SELECT json_build_object('place', place_id, 'type', place_type,
            'content_hash', content_hash, 'version', type_table_version) FROM place_containment""")}
        targets = stale(places, chunks, types, saved)
        for target in targets:
            print(json.dumps(target, ensure_ascii=False))
        print(f"다시 읽을 장소 {len({each['placeId'] for each in targets})}곳, 종류까지 세면 {len(targets)}건", file=sys.stderr)
        return
    loaded, changed = load(places, chunks, types, json.loads(DECISIONS.read_text(encoding="utf-8")))
    body = json.dumps(loaded, ensure_ascii=False).replace("'", "''")
    psql(*place_db, f"""BEGIN; DELETE FROM place_containment;
        INSERT INTO place_containment SELECT * FROM jsonb_populate_recordset(NULL::place_containment, '{body}'::jsonb); COMMIT;""")
    print("채움", len(loaded), dict(Counter(str(row["status"]) for row in loaded)), "글이 바뀌어 채우지 않은 장소", changed)


if __name__ == "__main__":
    main(Command(sys.argv[1]), *sys.argv[2:])
