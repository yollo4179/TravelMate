"""확실하지 않은 곳으로 채우기 전과 후를 견주고, 채운 곳을 모두 적는다. LLM은 부르지 않는다.

사용법: python -X utf8 uncertain.py <queries.jsonl> <앞 실행 폴더> <뒤 실행 폴더> <채점표를 쓸 파일>
채점표에는 보여 준 문장이 그대로 들어가므로 커밋하지 않는다.
"""
import sys
from pathlib import Path

from partly_confirmed import Row, answer, comparable, events, results, rows

UNCERTAIN = "UNCERTAIN"
CONFIRMED_FIELDS = ("items", "placeNotes")


def section(row: Row) -> list[Row]:
    """구역에 나온 장소와 그 줄."""
    partly = answer(row).get("partlyConfirmed")
    if not partly:
        return []
    return [{"id": card["placeId"], "name": card["name"], "lines": note["lines"]}
            for card, note in zip(partly["items"], partly["placeNotes"], strict=True)]


def is_uncertain(place: Row) -> bool:
    return any(line["kind"] == UNCERTAIN for line in place["lines"])


def doubtful(conditions: list[Row], split: Row) -> list[tuple[str, str]]:
    """근거 확인을 통과하지 못한 조건과 그 단계. 화면의 이름표가 아니라 서버의 판정 기록에서 센다."""
    levels = {(part["text"], part["level"]) for parts in split["parts"].values() for part in parts}
    failed = {condition["text"] for condition in conditions if condition["verdict"] != "MET"}
    return sorted((text, level) for text, level in levels if text in failed)


def main() -> None:
    names = [row["id"] for row in rows(Path(sys.argv[1]))]
    before_run, after_run = Path(sys.argv[2]), Path(sys.argv[3])
    before, after = results(before_run), results(after_run)
    splits, states = events(after_run, "CONDITION_LEVELS"), events(after_run, "PARTLY_CONFIRMED")
    old = {name: [place["id"] for place in section(before[name]) if not is_uncertain(place)] for name in names}
    kept = {name: [place["id"] for place in section(after[name]) if not is_uncertain(place)] for name in names}
    filled = {name: [place for place in section(after[name]) if is_uncertain(place)] for name in names}
    confirmed = {name for name in names if answer(after[name])["items"]}
    partly, uncertain = {name for name in names if kept[name]}, {name for name in names if filled[name]}
    print("질문", len(names))
    print("확인된 추천이 달라진 질문", [name for name in names if any(comparable(before[name], field) != comparable(after[name], field) for field in CONFIRMED_FIELDS)])
    print("기존 새 구역이 달라진 질문", [(name, old[name], kept[name]) for name in names if old[name] != kept[name]])
    print("1곳 이상: 확인된 추천", len(confirmed), "/ 기존 새 구역", len(partly), "(확인 0곳", len(partly - confirmed), ") / 이번 기능", len(uncertain), sorted(uncertain))
    print("하나라도 나온 질문", len(confirmed | partly | uncertain), "/ 이번 기능으로만 나온 질문", sorted(uncertain - partly - confirmed))
    sheet, musts, number = [], [], 0
    for name in names:
        for place in filled[name]:
            job = after[name]["job"]["jobId"]
            state = next(each for each in states[job]["places"] if each["placeId"] == place["id"])
            levels = doubtful(state["conditions"], splits[job]["split"])
            musts += [(name, place["name"], text) for text, level in levels if level == "MUST"]
            number += 1
            sheet += [f"## {number}. {name} {after[name]['query']}", f"{place['name']} ({place['id']}) / {levels}", *(f"- {line['kind']} {line['text']}" for line in place["lines"]), ""]
    print("이번 기능으로 나온 곳", number, "/ 필수 조건이 확실하지 않은 곳", len(musts), musts)
    Path(sys.argv[4]).write_text("\n".join(sheet), encoding="utf-8", newline="\n")


if __name__ == "__main__":
    main()
