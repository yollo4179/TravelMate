"""새 구역을 끈 실행과 켠 실행을 견주고, 질문마다 조건 나누기와 새 구역을 표로 만든다. LLM은 부르지 않는다.

사용법: python -X utf8 partly_confirmed.py <expected.jsonl> <끈 실행 폴더> <켠 실행 폴더> <표를 쓸 파일>
표에는 후기 인용문을 넣지 않는다.
"""
import json
import re
import statistics
import sys
from collections import Counter
from pathlib import Path
from typing import Any

Row = dict[str, Any]
RUN_ID = re.compile(r"[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
LEVELS = {"MUST": "필수", "PREFER": "선호"}
LABELS = {"CONFIRMED", "UNVERIFIED"}
VERDICTS = {"MET": "확인", "NO_EVIDENCE": "미확인", "UNMET": "불충족", "CONFLICTING": "엇갈림"}


def rows(path: Path) -> list[Row]:
    return [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines()]


def results(run: Path) -> dict[str, Row]:
    return {row["id"]: row for row in rows(run / "results.jsonl")}


def events(run: Path, kind: str) -> dict[str, Row]:
    observed = rows(run / "app" / "observations" / "execution.jsonl")
    return {event["jobId"]: event["payload"] for event in observed if event["event"] == kind and event["jobId"]}


def answer(row: Row) -> Row:
    return row["job"]["result"]


def comparable(row: Row, field: str) -> str:
    """근거 번호 앞에는 실행마다 새로 만드는 ID가 붙어서 빼고 견준다."""
    return RUN_ID.sub("", json.dumps(answer(row)[field], ensure_ascii=False, sort_keys=True))


def unchanged(off: Row, on: Row) -> bool:
    """새 구역 말고는 추천, 이유, 대사, 확인 안 된 곳까지 모두 같아야 한다."""
    fields = ("items", "placeNotes", "dialogue", "unconfirmed", "location", "termination")
    return all(comparable(off, field) == comparable(on, field) for field in fields)


def table(expected: list[Row], on: dict[str, Row], splits: dict[str, Row]) -> tuple[list[str], list[str]]:
    lines, wrong = ["| 질문 | 조건(단계) | 읽은 종류 | 뺀 종류 | 기대 | 판단 |", "|---|---|---|---|---|---|"], []
    for want in expected:
        row = on[want["id"]]
        split = splits.get(row["job"]["jobId"])
        wanted = ", ".join(want["placeTypes"]) or "없음"
        if want["excludedPlaceTypes"]:
            wanted += f" (빼기 {', '.join(want['excludedPlaceTypes'])})"
        if split is None:
            wrong.append(want["id"])
            lines.append(f"| {want['id']} {row['query']} | 나누지 못함 | - | - | {wanted} | 실패 |")
            continue
        read = split["split"]
        same = sorted(read["placeTypes"]) == sorted(want["placeTypes"]) and sorted(read["excludedPlaceTypes"]) == sorted(want["excludedPlaceTypes"])
        if not same:
            wrong.append(want["id"])
        conditions = "<br>".join(f"{text} → " + (" / ".join(f"{part['label']} ({LEVELS[part['level']]})" for part in parts) or "세지 않음")
                                 for text, parts in read["parts"].items()) + ("<br>놓친 필수 있음" if read["missesMust"] else "")
        verdict = ("맞음" if same else "**틀림**") + (" (애매한 질문)" if "ambiguous" in want else "")
        lines.append(f"| {want['id']} {row['query']} | {conditions} | {', '.join(read['placeTypes']) or '없음'} | {', '.join(read['excludedPlaceTypes']) or '-'} | {wanted} | {verdict} |")
    return lines, wrong


def section(expected: list[Row], on: dict[str, Row], shown: dict[str, Row]) -> list[str]:
    lines = ["| 질문 | 확인된 곳 | 새 구역의 장소 | 종류 확인 | 조건별 상태 | 이름표 |", "|---|---:|---|---|---|---|"]
    for want in expected:
        row = on[want["id"]]
        partly = answer(row).get("partlyConfirmed")
        if not partly:
            continue
        states = {place["placeId"]: place for place in shown[row["job"]["jobId"]]["places"]}
        for card, note in zip(partly["items"], partly["placeNotes"], strict=True):
            state = states[card["placeId"]]
            conditions = "<br>".join(f"{each['text']}: {VERDICTS[each['verdict']]}" for each in state["conditions"])
            lines.append(f"| {want['id']} {row['query']} | {len(answer(row)['items'])} | {card['name']} ({card['placeId']}) | {state['type'] or '말하지 않음'} | {conditions} | {'<br>'.join(line['text'] for line in note['lines'] if line['kind'] in LABELS)} |")
    return lines


def main() -> None:
    expected = rows(Path(sys.argv[1]))
    off_run, on_run = Path(sys.argv[2]), Path(sys.argv[3])
    off, on = results(off_run), results(on_run)
    names = [want["id"] for want in expected]
    changed = [name for name in names if not unchanged(off[name], on[name])]
    splits, shown = events(on_run, "CONDITION_LEVELS"), events(on_run, "PARTLY_CONFIRMED")
    lines, wrong = table(expected, on, splits)
    counts = {name: len(answer(on[name])["items"]) for name in names}
    filled = {name for name in names if answer(on[name]).get("partlyConfirmed")}
    none = [name for name in names if counts[name] == 0]
    # 추천이 다 끝난 뒤 조건 나누기를 더 기다린 시간이라 답이 늦어진 만큼이다.
    waited = [payload["waitedMs"] for payload in shown.values()]
    turns = [event["payload"] for event in rows(on_run / "app" / "observations" / "execution.jsonl") if event["event"] == "MODEL_TURN"]
    calls, checks = ([turn["durationMs"] for turn in turns if turn["stage"] == stage] for stage in ("CONDITION_LEVELS", "OPPOSING_EVIDENCE"))
    print("질문", len(names), "/ 켜기 전과 다른 질문", changed)
    print("끈 실행에서 새 구역이 나온 질문", [name for name in names if answer(off[name]).get("partlyConfirmed")])
    print("확인된 곳 3/1~2/0:", Counter("3" if count == 3 else "0" if count == 0 else "1~2" for count in counts.values()))
    print("종류를 기대와 다르게 읽은 질문", len(wrong), wrong)
    print(f"확인된 추천 성공률 {len(names) - len(none)}/{len(names)}, 새 구역까지 합친 응답률 {sum(counts[name] > 0 or name in filled for name in names)}/{len(names)}")
    print("확인된 곳이 0곳인 질문", len(none), "가운데 새 구역이 생긴 질문", sorted(filled & set(none)), "/ 1곳인 질문 가운데", sorted(filled - set(none)))
    for label, values in (("조건 나누기 호출", calls), ("반대 근거 호출", checks), ("답이 늦어진 시간", waited)):
        if values:
            print(f"{label}: n={len(values)} 중앙값={statistics.median(values):.0f}ms 최대={max(values):.0f}ms")
    Path(sys.argv[4]).write_text("\n".join([f"## 질문 {len(names)}개", "", *lines, "", "## 새 구역에 나온 곳", "", *section(expected, on, shown), ""]), encoding="utf-8", newline="\n")


if __name__ == "__main__":
    main()
