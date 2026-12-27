"""후기를 모두 넣었을 때와 아닐 때의 비교. 질문을 모으고, 근거를 가려 섞고, 고정한 라벨로 센다. LLM은 부르지 않는다.

사용법: python -X utf8 review_compare.py <prepare|blind|score> <결과 폴더>
후기 원문은 결과 폴더에만 쓴다. score가 화면에 쓰는 표에는 원문이 없다.
"""
import hashlib
import json
import random
import statistics
import sys
from collections import Counter, defaultdict
from enum import StrEnum
from pathlib import Path
from typing import Any

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "fixed_search"))
from replay_proxy import INPUT_PRICE, OUTPUT_PRICE, Output, completed_response, stream_of, user_input  # noqa: E402

Row = dict[str, Any]
SEED = 20261227
SIDES = ("off", "on")
DATASETS = Path("Evaluation/datasets")
RUNS = Path("Evaluation/runs/contextual")
SAVED = (
    RUNS / "preference-tier/20261227-03/answers.jsonl",
    RUNS / "router-model/20261227-02/b/router-answers.jsonl",
    RUNS / "router-model/20261227-02/b-mini/mini@1/answers.jsonl",
)
APP_RUN = RUNS / "preference-tier/20261227-03/real"
FRESH_FROM_NO_CHECK = 10
PAID = (Output.JUDGMENT, Output.CONDITION_LEVELS, Output.OPPOSING_EVIDENCE)


class Label(StrEnum):
    RIGHT = "맞음"
    WEAK = "약함"
    WRONG = "틀림"


def rows(path: Path) -> list[Row]:
    return [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines()]


def write(path: Path, found: list[Row]) -> None:
    path.write_text("".join(json.dumps(row, ensure_ascii=False) + "\n" for row in found), encoding="utf-8", newline="\n")


def prepare(out: Path) -> None:
    out.mkdir(parents=True, exist_ok=True)
    app = [{"id": row["id"], "query": row["request"]["message"], "region": row["request"]["searchContext"]["region"]}
           for row in rows(DATASETS / "partly-confirmed-app-v1.0.0/questions.jsonl")]
    groups = {
        "fixed": rows(DATASETS / "experience-fixed-search-v1.0.0/queries.jsonl"),
        "no-check": rows(DATASETS / "no-check-trial-v1.0.0/questions.jsonl"),
        "app": app,
        "first-use": rows(DATASETS / "review-delivery-v1.0.0/questions.jsonl"),
    }
    questions = [{**row, "set": group} for group, found in groups.items() for row in found]
    write(out / "queries.jsonl", questions)
    fresh = {row["query"] for group in ("app", "first-use") for row in groups[group]}
    fresh |= {row["query"] for row in random.Random(SEED).sample(groups["no-check"], FRESH_FROM_NO_CHECK)}
    write(out / "fresh.jsonl", [row for row in questions if row["query"] in fresh])
    # 판정 답의 message는 질문이다. 시간을 재려고 새로 부를 질문의 판정은 저장본에서 뺀다.
    saved = {row["key"]: row for path in SAVED for row in rows(path) if row["message"] not in fresh or row["key"].startswith(Output.ROUTER)}
    routed = [json.loads(event["payload"]["content"]) for event in rows(APP_RUN / "app/observations/execution.jsonl")
              if event["event"] == "ROUTE" and event["payload"]["stage"] == "ROUTER"]
    for question, answer in zip(app, routed):
        key = f"{Output.ROUTER}:{question['query']}"
        saved[key] = {"key": key, "message": question["query"], "stream": stream_of(answer)}
    write(out / "answers.jsonl", list(saved.values()))
    print(Counter(row["set"] for row in questions), "새로 부를 판정", len(fresh), "저장된 답", len(saved))


def judgment_inputs(run: Path) -> dict[str, Row]:
    bodies = [row["body"] for row in rows(run / "llm-inputs.jsonl")]
    return {found["message"]: found for found in (user_input(body) for body in bodies if body["text"]["format"]["name"] == Output.JUDGMENT)}


def candidates_hash(judged: Row) -> str:
    """후보가 같은지 볼 값. 후기 문장은 켠 쪽에서 늘어나므로 뺀다."""
    places = [(place["placeId"], [sentence["text"] for sentence in place["sentences"] if sentence["from"] == "장소 설명"]) for place in judged["places"]]
    return hashlib.sha256(json.dumps([judged["searchQuery"], places], ensure_ascii=False).encode()).hexdigest()


def items(result: Row) -> list[int]:
    return [item["placeId"] for item in (result["job"].get("result") or {}).get("items") or []]


def shown(run: Path) -> dict[str, dict[tuple[int, str], list[str]]]:
    """질문마다 확인된 추천의 (장소, 조건)과 보여준 근거 문장."""
    judged = judgment_inputs(run)
    support = {event["jobId"]: event["payload"]["confirmed"] for event in rows(run / "app/observations/execution.jsonl") if event["event"] == "SUPPORT_CHECK"}
    found = {}
    for result in rows(run / "results.jsonl"):
        places = {place["placeId"]: place for place in judged.get(result["query"], {"places": []})["places"]}
        texts = {(place_id, sentence["id"]): sentence["text"] for place_id, place in places.items() for sentence in place["sentences"]}
        found[result["id"]] = {
            (kept["placeId"], kept["condition"]): [texts[kept["placeId"], number] for number in kept["sentenceIds"]]
            for kept in support.get(result["job"]["jobId"], []) if kept["placeId"] in items(result)
        }
    return found


def require_same_candidates(out: Path) -> None:
    before, after = (judgment_inputs(out / side) for side in SIDES)
    changed = [message for message in before.keys() | after.keys()
               if message not in before or message not in after or candidates_hash(before[message]) != candidates_hash(after[message])]
    if changed:
        raise SystemExit(f"후보가 다른 질문이 있어 비교를 멈춥니다: {changed}")
    print("후보, 순서, 검색 문장이 같은 질문", len(before))


def require_reviews_read(out: Path) -> None:
    """후기를 읽지 못하면 앱은 끈 쪽과 같은 근거로 판정한다. 그런 실행은 켠 쪽이 아니다."""
    failed = (out / "on/app/server.log").read_text(encoding="utf-8", errors="replace").count("저장된 후기 읽기 실패")
    if failed:
        raise SystemExit(f"켠 쪽이 후기를 {failed}번 읽지 못해 비교를 멈춥니다")


def evidence(found: dict[str, dict[tuple[int, str], list[str]]]) -> list[tuple[str, str, int, str]]:
    return [(question, condition, place_id, text) for question, kept in found.items() for (place_id, condition), texts in kept.items() for text in texts]


def blind(out: Path) -> None:
    require_reviews_read(out)
    require_same_candidates(out)
    merged = sorted({entry for side in SIDES for entry in evidence(shown(out / side))})
    random.Random(SEED).shuffle(merged)
    names = {place["placeId"]: place["name"] for side in SIDES for judged in judgment_inputs(out / side).values() for place in judged["places"]}
    queries = {row["id"]: row["query"] for row in rows(out / "queries.jsonl")}
    write(out / "key.jsonl", [{"n": number, "entry": entry} for number, entry in enumerate(merged, 1)])
    grouped = defaultdict(list)
    for number, (question, condition, place_id, text) in enumerate(merged, 1):
        grouped[question, condition].append(f"{number} | {names[place_id]} | {text}")
    (out / "blind.md").write_text("\n".join(f"## {queries[question]} / 조건: {condition}\n" + "\n".join(lines) for (question, condition), lines in grouped.items()), encoding="utf-8")
    print("가려서 채점할 근거", len(merged))


def cost(out: Path, side: str) -> dict[str, float]:
    """양쪽 모두 새로 부른 질문마다 든 토큰 값. 저장된 답 일부에는 토큰 수가 없어 그런 질문은 세지 않는다."""
    fresh = {row["id"] for row in rows(out / "fresh.jsonl")}
    streams = {row["key"]: row["stream"] for row in rows(out / "answers.jsonl")}
    ids = {row["query"]: row["id"] for row in rows(out / "queries.jsonl")}
    spent: dict[str, float] = defaultdict(float)
    current = None
    for row in rows(out / side / "llm-inputs.jsonl"):
        body = row["body"]
        name = body["text"]["format"]["name"]
        if name == Output.ROUTER:
            current = ids[user_input(body)["message"]]
        if name in PAID and current in fresh:
            usage = completed_response(streams[hashlib.sha256(json.dumps(body, sort_keys=True, ensure_ascii=False).encode()).hexdigest()])["usage"]
            spent[current] += usage["input_tokens"] * INPUT_PRICE + usage["output_tokens"] * OUTPUT_PRICE
    return spent


def delivered(out: Path, side: str) -> dict[str, int]:
    return {message: sum(sentence["from"] != "장소 설명" for place in judged["places"] for sentence in place["sentences"])
            for message, judged in judgment_inputs(out / side).items()}


def summary(run: Path, ids: set[str], labels: dict[tuple, Label]) -> Row:
    found = {question: kept for question, kept in shown(run).items() if question in ids}
    results = [row for row in rows(run / "results.jsonl") if row["id"] in ids]
    counts = [len(items(row)) for row in results]
    graded = Counter(labels[entry] for entry in evidence(found))
    wrong_places = {(question, place_id) for question, kept in found.items() for (place_id, condition), texts in kept.items()
                    if all(labels[question, condition, place_id, text] == Label.WRONG for text in texts)}
    return {"3곳": sum(count >= 3 for count in counts), "1~2곳": sum(0 < count < 3 for count in counts), "0곳": sum(count == 0 for count in counts),
            "추천": sum(counts), **{label.value: graded[label] for label in Label}, "근거": sum(graded.values()), "어긋난 추천": len(wrong_places),
            "실패": sum(row["job"]["status"] != "SUCCEEDED" for row in results)}


def judgment_times(out: Path, side: str) -> dict[str, float]:
    jobs = {row["job"]["jobId"]: row["id"] for row in rows(out / side / "results.jsonl")}
    fresh = {row["id"] for row in rows(out / "fresh.jsonl")}
    reads = {row["id"]: row["ms"] for row in rows(out / "review-read-times.jsonl")} if side == "on" else {}
    return {jobs[event["jobId"]]: event["payload"]["durationMs"] + reads.get(jobs[event["jobId"]], 0)
            for event in rows(out / side / "app/observations/execution.jsonl")
            if event["event"] == "MODEL_TURN" and event["payload"]["stage"] == "JUDGMENT" and jobs.get(event["jobId"]) in fresh}


def score(out: Path) -> None:
    entries = {row["n"]: tuple(row["entry"]) for row in rows(out / "key.jsonl")}
    given = json.loads((out / "labels.json").read_text(encoding="utf-8"))
    labels = {entry: Label(given[str(number)]) for number, entry in entries.items()}
    questions = rows(out / "queries.jsonl")
    groups = {"전체": {row["id"] for row in questions}} | {name: {row["id"] for row in questions if row["set"] == name} for name in dict.fromkeys(row["set"] for row in questions)}
    table = {}
    for name, ids in groups.items():
        messages = {row["query"] for row in questions if row["id"] in ids}
        for side in SIDES:
            spent, given_reviews = cost(out, side), delivered(out, side)
            table[name, side] = summary(out / side, ids, labels) | {
                "질문당 비용($, 새로 부른 질문)": round(statistics.mean([value for question, value in spent.items() if question in ids] or [0]), 5),
                "전달된 후기 문장": sum(count for message, count in given_reviews.items() if message in messages),
            }
            print(name, side, json.dumps(table[name, side], ensure_ascii=False))
    times = {side: judgment_times(out, side) for side in SIDES}
    print("판정 시간", {side: (len(found), round(statistics.median(found.values()))) for side, found in times.items()})
    off, on, off_new, on_new = table["전체", "off"], table["전체", "on"], table["first-use", "off"], table["first-use", "on"]
    share = lambda side, label: 100 * side[label] / max(side["근거"], 1)  # noqa: E731
    criteria = {
        "1. 0곳이 20% 이상 줄어든다": (off["0곳"] - on["0곳"]) / off["0곳"] >= .2,
        "2. 처음 쓰는 20개에서 0곳이 늘지 않는다": on_new["0곳"] <= off_new["0곳"],
        "3. 맞음이 3%포인트 넘게 떨어지지 않는다": share(on, Label.RIGHT) >= share(off, Label.RIGHT) - 3,
        "4. 틀림과 어긋난 추천이 각각 5% 이하다": share(on, Label.WRONG) <= 5 and 100 * on["어긋난 추천"] / max(on["추천"], 1) <= 5,
        "5. 판정 시간 중앙값이 1초 넘게 늘지 않는다": statistics.median(times["on"].values()) - statistics.median(times["off"].values()) <= 1000,
    }
    print(json.dumps(criteria, ensure_ascii=False, indent=1), "켠다" if all(criteria.values()) else "켜지 않는다")


COMMANDS = {"prepare": prepare, "blind": blind, "score": score}

if __name__ == "__main__":
    COMMANDS[sys.argv[1]](Path(sys.argv[2]))
