"""장소 소개 글의 문장을 "지금 정보"와 "옛이야기"로 나눌 수 있는지 고정한 정답 60개로 잰다. DB는 읽기만 한다.

사용법 (저장소 루트에서)
  python -X utf8 -m Evaluation.tracks.search.description_kinds.describe sample <뽑은 문장 파일>
  python -X utf8 -m Evaluation.tracks.search.description_kinds.describe measure <정답 파일> <결과 폴더>
measure는 유료이고 결과 폴더의 원장으로 비용을 막는다.
2026-12-27에 60개 중 46개(76.7%)만 맞아 기준(90%)을 넘지 못했다. 그래서 전체를 나누거나 저장하는 코드는 두지 않는다.
"""
import base64
import json
import random
import re
import subprocess
import sys
import urllib.request
from collections.abc import Iterable
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass
from enum import StrEnum
from pathlib import Path
from typing import Any

from Evaluation.tracks.search.fixed_search.replay_proxy import INPUT_PRICE, OUTPUT_PRICE, Ledger, append

HERE = Path(__file__).parent
PROMPT = (HERE / "prompt.txt").read_text(encoding="utf-8")
SCHEMA_NAME = "description_kinds_v1"
TEST_DB = "travel_db_test"
BATCH = 5
WORKERS = 6
LIMIT_USD = 0.55
SEED = 20261227
SHORTEST_SAMPLE = 15
# 옛이야기가 드물어 그대로 뽑으면 몇 개 나오지 않는다. 낱말로 층만 나누고, 층 안에서는 무작위로 뽑는다.
STORY_WORDS = re.compile(r"전설|설화|유래|불리|불렀|이름|지명|왕|대군|장군|임금|태조|세종|고종")
HISTORY_WORDS = re.compile(r"\d년|시대|조선|고려|일제|세기|건립|창건|전쟁")
STRATA = {"이야기 낱말": 24, "역사 낱말": 18, "나머지": 18}


class Kind(StrEnum):
    NOW = "NOW"  # 지금 정보
    OLD_STORY = "OLD_STORY"  # 옛이야기


@dataclass(frozen=True)
class Place:
    place_id: int
    description: str
    ends: list[int]

    @property
    def segments(self) -> list[str]:
        """앞뒤 공백까지 든 문장. 이으면 원문이 된다."""
        return [self.description[start:end] for start, end in zip([0, *self.ends], self.ends)]


def psql(database: str, sql: str) -> str:
    command = ["docker", "exec", "-i", "travelmate-postgis-test", "psql", "-U", "travel_search", "-d", database, "-v", "ON_ERROR_STOP=1", "-qtA"]
    return subprocess.run(command, input=sql, capture_output=True, encoding="utf-8", check=True).stdout


def sentence_ends(texts: list[str]) -> list[list[int]]:
    if not texts:
        return []
    lines = "\n".join(base64.b64encode(text.encode()).decode() for text in texts)
    printed = subprocess.run(["java", str(HERE / "Split.java")], input=lines, capture_output=True, encoding="ascii", check=True).stdout
    return [[int(end) for end in line.split()] for line in printed.splitlines()]


def places(database: str, condition: str = "true") -> list[Place]:
    rows = json.loads(psql(database, f"""select coalesce(json_agg(json_build_array(p.id, p.description) order by p.id), '[]')
        from places p where p.status = 'ACTIVE' and trim(coalesce(p.description, '')) <> '' and {condition};"""))
    return [Place(place_id, text, ends) for (place_id, text), ends in zip(rows, sentence_ends([text for _, text in rows]), strict=True)]


def batches(found: list[Place]) -> list[list[Place]]:
    return [found[start:start + BATCH] for start in range(0, len(found), BATCH)]


def request_body(group: list[Place]) -> dict[str, Any]:
    view = {"places": [{"placeId": place.place_id, "sentences": [{"id": number, "text": segment.strip()} for number, segment in enumerate(place.segments, 1)]}
                       for place in group]}
    answer = {"type": "object", "additionalProperties": False, "required": ["placeId", "oldStories"],
              "properties": {"placeId": {"type": "integer"}, "oldStories": {"type": "array", "items": {"type": "integer"}}}}
    schema = {"type": "object", "additionalProperties": False, "required": ["places"], "properties": {"places": {"type": "array", "items": answer}}}
    return {"model": settings()["EVAL_OPENAI_MODEL"], "reasoning": {"effort": "none"}, "store": False, "max_output_tokens": 2048,
            "input": [{"role": "system", "content": PROMPT}, {"role": "user", "content": json.dumps(view, ensure_ascii=False)}],
            "text": {"format": {"type": "json_schema", "name": SCHEMA_NAME, "strict": True, "schema": schema}}}


def settings() -> dict[str, Any]:
    return json.loads(Path(".env.evaluation.json").read_text(encoding="utf-8"))


def send(body: dict[str, Any], ledger: Ledger) -> dict[str, Any]:
    ledger.require_budget()
    headers = {"Authorization": f"Bearer {settings()['EVAL_OPENAI_API_KEY']}", "Content-Type": "application/json"}
    with urllib.request.urlopen(urllib.request.Request("https://api.openai.com/v1/responses", json.dumps(body).encode(), headers), timeout=120) as response:
        received = json.load(response)
    ledger.record(SCHEMA_NAME, received["usage"])
    if received["status"] != "completed":
        raise ValueError(f"답이 끝나지 않았습니다: {received['status']}")
    return json.loads("".join(part["text"] for item in received["output"] for part in item.get("content") or [] if part["type"] == "output_text"))


def kinds(group: list[Place], answer: dict[str, Any]) -> dict[int, list[Kind]]:
    """장소를 빠뜨리거나 없는 번호를 댄 답은 쓰지 않는다."""
    stories = {each["placeId"]: set(each["oldStories"]) for each in answer["places"]}
    if len(answer["places"]) != len(group) or stories.keys() != {place.place_id for place in group}:
        raise ValueError("물은 장소와 답한 장소가 다릅니다")
    if any(not stories[place.place_id] <= set(range(1, len(place.ends) + 1)) for place in group):
        raise ValueError("없는 문장 번호를 답했습니다")
    return {place.place_id: [Kind.OLD_STORY if number in stories[place.place_id] else Kind.NOW for number in range(1, len(place.ends) + 1)] for place in group}


def classified(found: list[Place], out: Path) -> Iterable[tuple[list[Place], dict[int, list[Kind]]]]:
    out.mkdir(parents=True, exist_ok=True)
    path = out / "llm-cost.jsonl"
    spent = json.loads(path.read_text(encoding="utf-8").splitlines()[-1])["total"] if path.exists() else 0.0
    ledger = Ledger(path, LIMIT_USD, spent)

    def ask(group: list[Place]) -> tuple[list[Place], dict[int, list[Kind]]]:
        answer = send(request_body(group), ledger)
        append(out / "answers.jsonl", {"placeIds": [place.place_id for place in group], "answer": answer})
        return group, kinds(group, answer)

    with ThreadPoolExecutor(WORKERS) as pool:
        yield from pool.map(ask, batches(found))


def stratum(text: str) -> str:
    return "이야기 낱말" if STORY_WORDS.search(text) else "역사 낱말" if HISTORY_WORDS.search(text) else "나머지"


def sample(path: Path) -> None:
    pool = [(place.place_id, number, segment.strip()) for place in places(TEST_DB) for number, segment in enumerate(place.segments, 1)
            if len(segment.strip()) >= SHORTEST_SAMPLE]
    layers = {name: [entry for entry in pool if stratum(entry[2]) == name] for name in STRATA}
    print("문장", len(pool), {name: len(found) for name, found in layers.items()})
    chosen = random.Random(SEED)
    rows = [{"placeId": place_id, "sentence": number, "stratum": name, "text": text}
            for name, count in STRATA.items() for place_id, number, text in chosen.sample(layers[name], count)]
    path.write_text("".join(json.dumps(row, ensure_ascii=False) + "\n" for row in rows), encoding="utf-8", newline="\n")


def measure(path: Path, out: Path) -> None:
    expected = [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines()]
    ids = ",".join(str(row["placeId"]) for row in expected)
    found = places(TEST_DB, f"p.id in ({ids})")
    texts = {(place.place_id, number): segment.strip() for place in found for number, segment in enumerate(place.segments, 1)}
    if any(texts[row["placeId"], row["sentence"]] != row["text"] for row in expected):
        raise SystemExit("정답을 정한 뒤 소개 글이 바뀌었습니다")
    answers = {place_id: labels for _, group in classified(found, out) for place_id, labels in group.items()}
    wrong = [{**row, "answered": answers[row["placeId"]][row["sentence"] - 1]} for row in expected if answers[row["placeId"]][row["sentence"] - 1] != row["kind"]]
    now = sum(row["kind"] == Kind.NOW for row in expected)
    lost = sum(row["kind"] == Kind.NOW for row in wrong)
    print(f"맞음 {len(expected) - len(wrong)}/{len(expected)} = {1 - len(wrong) / len(expected):.1%} (90% 이상)")
    print(f"지금 정보를 옛이야기로 잘못 나눔 {lost}/{now} = {lost / now:.1%} (5% 이하)")
    for row in wrong:
        print(json.dumps(row, ensure_ascii=False))


COMMANDS = {
    "sample": lambda arguments: sample(Path(arguments[0])),
    "measure": lambda arguments: measure(Path(arguments[0]), Path(arguments[1])),
}

if __name__ == "__main__":
    COMMANDS[sys.argv[1]](sys.argv[2:])
