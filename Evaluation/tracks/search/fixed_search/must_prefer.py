"""필수·선호 판정을 고정한 정답과 견준다. 채점 규칙은 datasets/must-prefer-v1.0.0/README.md에 미리 정했다. LLM은 부르지 않는다.

사용법: python -X utf8 must_prefer.py <expected.jsonl> <실행 폴더> <표를 쓸 파일>
"""
import sys
from collections import Counter
from difflib import SequenceMatcher
from enum import StrEnum
from pathlib import Path
from typing import Any

from partly_confirmed import LEVELS, events, results, rows

Row = dict[str, Any]
# 띄어쓰기를 뺀 글자가 이만큼 이어서 겹치면 같은 말에서 나온 것으로 본다.
MIN_OVERLAP = 2


class Outcome(StrEnum):
    RIGHT = "맞음"
    MUST_AS_PREFER = "필수를 선호로"
    PREFER_AS_MUST = "선호를 필수로"
    MISSED = "빠뜨림"
    ALLOWED_COUNTED = "허락한 말을 조건으로 셈"
    UNSPLIT = "나누지 못함"


def letters(text: str) -> str:
    return "".join(filter(str.isalnum, text))


def overlap(first: str, second: str) -> int:
    first, second = letters(first), letters(second)
    return SequenceMatcher(None, first, second, autojunk=False).find_longest_match().size


def judged(want: Row, parts: list[Row]) -> Outcome:
    levels = {part["level"] for part in parts if overlap(want["said"], part["said"]) >= MIN_OVERLAP}
    if not levels:
        return Outcome.MISSED
    # 하나를 여럿으로 나눴으면 하나라도 필수일 때 필수로 본다.
    answered = "MUST" if "MUST" in levels else "PREFER"
    if answered == want["level"]:
        return Outcome.RIGHT
    return Outcome.MUST_AS_PREFER if want["level"] == "MUST" else Outcome.PREFER_AS_MUST


def counted_as_condition(allowed: str, conditions: list[Row], parts: list[Row]) -> bool:
    """허락한 말에서 나온 부분이 있는지. 바란 조건의 말과 더 많이 겹치는 부분은 그 조건의 것이다."""
    return any(overlap(allowed, part["said"]) > max((overlap(want["said"], part["said"]) for want in conditions), default=0) for part in parts)


def score(want: Row, split: Row | None) -> tuple[list[Outcome], list[Row]]:
    if split is None:
        return [Outcome.UNSPLIT] * len(want["conditions"]), []
    parts = [part for found in split["split"]["parts"].values() for part in found]
    # 뽑은 조건에 없던 필수를 따로 알렸으면 앱은 아무 곳도 보이지 않으므로 필수로 읽은 것이다.
    parts += [{**missed, "level": "MUST", "label": missed["text"]} for missed in split["answer"]["missedMusts"]]
    outcomes = [judged(condition, parts) for condition in want["conditions"]]
    outcomes += [Outcome.ALLOWED_COUNTED for allowed in want["allowed"] if counted_as_condition(allowed, want["conditions"], parts)]
    return outcomes, parts


def main() -> None:
    expected, run = rows(Path(sys.argv[1])), Path(sys.argv[2])
    answered, splits = results(run), events(run, "CONDITION_LEVELS")
    lines, counts, right_questions = ["| 질문 | 정답 | 읽은 것 | 결과 |", "|---|---|---|---|"], Counter(), 0
    for want in expected:
        row = answered[want["id"]]
        outcomes, parts = score(want, splits.get(row["job"]["jobId"]))
        counts.update(outcomes)
        right_questions += set(outcomes) == {Outcome.RIGHT}
        truth = "<br>".join([f"{each['text']} ({LEVELS[each['level']]})" for each in want["conditions"]] + [f"허락: {allowed}" for allowed in want["allowed"]])
        read = "<br>".join(f"{part['text']} ({LEVELS[part['level']]}) ← {part['said']}" for part in parts)
        lines.append(f"| {want['id']} {row['query']} | {truth} | {read or '-'} | {', '.join(outcomes)} |")
    conditions = sum(len(want["conditions"]) for want in expected)
    print(f"질문 {right_questions}/{len(expected)}, 조건 {counts[Outcome.RIGHT]}/{conditions}", {str(outcome): counts[outcome] for outcome in Outcome})
    print("틀린 질문", [line.split("|")[1].split()[0] for line in lines[2:] if not set(line.split("|")[4].strip().split(", ")) <= {Outcome.RIGHT}])
    Path(sys.argv[3]).write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")


if __name__ == "__main__":
    main()
