"""새 질문을 앱에 물어 근거 확인 문제를 모은다. 앱과 OpenAI 사이에 서서 판정의 입력과 원래 답만 적는다.

사용법: python -m Evaluation.tracks.search.support_check.collect proxy <자료 폴더> <비용 한도($)>
        python -m Evaluation.tracks.search.support_check.collect items <자료 폴더>
앱 안의 리랭커 확인(A) 결과는 여기서 읽지 않는다. 라벨을 고정하기 전에 보면 안 되기 때문이다.
"""
from __future__ import annotations

import json
import re
import sys
from enum import StrEnum
from http.server import ThreadingHTTPServer
from pathlib import Path
from typing import Any

from Evaluation.tracks.search.fixed_search.replay_proxy import (
    NO_EXPLANATION, PORT, FixedAnswer, Output, Send, answer_of, append, handler, user_input,
)

from .checks import Ledger

MET = "MET"
# 앱의 RecommendationJudge와 AppliedConditions가 조건에서 빼는 말. 지역은 모두 서울로 묻는다.
NOTHING_ASKED = re.compile(r"둘러볼 거리가? ?있(음|는 곳)|((둘러|가)?볼|갈) ?만한 (곳|데|장소|관광지|여행지)|곳|장소|관광지|여행지")
APPLIED_REGION = re.compile(r"(?<![가-힣])서울구?(?:\s*(?:에서|서|근처|주변|인근|부근|안|내|의|에|와|과))*(?=\s|$)")
LOCATION_WORD = re.compile(
    r"(?:에서|에|의|과|와|로|부터|까지|구|안|내|이내|근처|주변|인근|부근|거리|범위|반경|지역|위치|현재|지금|여기|가까운|가까움|가까이|있음|있는|위치함|곳|장소)(?:에서|에|의|인|로)?"
)


class Step(StrEnum):
    PROXY = "proxy"
    ITEMS = "items"


class RealAnswer:
    """실제 LLM에 그대로 보낸다."""

    def __init__(self, outputs: frozenset[Output]) -> None:
        self.outputs = outputs

    def is_applicable(self, output: str) -> bool:
        return output in self.outputs

    def execute(self, body: dict[str, Any], send: Send) -> str:
        return send(body)


class RecordedJudgment:
    def __init__(self, path: Path) -> None:
        self.path = path

    def is_applicable(self, output: str) -> bool:
        return output == Output.JUDGMENT

    def execute(self, body: dict[str, Any], send: Send) -> str:
        stream = send(body)
        append(self.path, {"input": user_input(body), "answer": answer_of(stream)})
        return stream


def spoken_condition(text: str) -> str | None:
    """앱처럼 지역 이름을 빼고, 바라는 점이 남지 않으면 None."""
    stripped = text.strip()
    rest = APPLIED_REGION.sub(" ", stripped)
    words = rest.split()
    if all(LOCATION_WORD.fullmatch(word) for word in words):
        return None
    if rest != stripped:
        while LOCATION_WORD.fullmatch(words[0]):
            words.pop(0)
        stripped = " ".join(words)
    return None if NOTHING_ASKED.fullmatch(stripped) else stripped


def met_supports(place_answers: list[dict[str, Any]], number: int, sentences: dict[int, Any]) -> list[Any]:
    """앱이 충족으로 받아들이는 근거 문장. 답이 어긋나거나 반대 근거가 있으면 빈 목록이다."""
    if len(place_answers) != 1:
        return []
    given = [judgment for judgment in place_answers[0]["judgments"] if judgment["condition"] == number]
    if len(given) != 1 or given[0]["verdict"] != MET or given[0]["opposes"]:
        return []
    ids = given[0]["supports"]
    return [sentences[id] for id in ids] if all(id in sentences for id in ids) else []


def items_of(question: dict[str, Any], judgment: dict[str, Any]) -> list[dict[str, Any]]:
    asked, answer = judgment["input"], judgment["answer"]
    return [
        {
            "id": f"{question['id']}-{place['placeId']}-{number}",
            "question_id": question["id"],
            "question": question["query"],
            "place_id": place["placeId"],
            "place_name": place["name"],
            "condition": condition,
            "sentences": [{"source": sentence["from"], "text": sentence["text"]} for sentence in supports],
        }
        for place in asked["places"]
        for number, text in enumerate(answer["conditions"], 1)
        if (condition := spoken_condition(text))
        if (supports := met_supports(
            [given for given in answer["places"] if given["placeId"] == place["placeId"]],
            number,
            {sentence["id"]: sentence for sentence in place["sentences"]},
        ))
    ]


def read(path: Path) -> list[dict[str, Any]]:
    return [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines()]


def proxy(source: Path, limit: float) -> None:
    registry = [
        RealAnswer(frozenset({Output.ROUTER, Output.LOCATION})),
        RecordedJudgment(source / "judgments.jsonl"),
        FixedAnswer(Output.EXPLANATION, lambda user: NO_EXPLANATION),
    ]
    ledger = Ledger(source / "llm-cost.jsonl", limit)
    ThreadingHTTPServer(("127.0.0.1", PORT), handler(registry, ledger, source / "llm-inputs.jsonl")).serve_forever()


def items(source: Path) -> None:
    judgments = {judgment["input"]["message"]: judgment for judgment in read(source / "judgments.jsonl")}
    asked = [question for question in read(source / "queries.jsonl") if question["query"] in judgments]
    found = [item for question in asked for item in items_of(question, judgments[question["query"]])]
    (source / "new-items.jsonl").write_text("".join(json.dumps(item, ensure_ascii=False) + "\n" for item in found), encoding="utf-8")
    print("판정까지 간 질문", len(asked), "충족 조건", len(found))


def main() -> None:
    step, source = Step(sys.argv[1]), Path(sys.argv[2])
    if step == Step.PROXY:
        return proxy(source, float(sys.argv[3]))
    items(source)


if __name__ == "__main__":
    main()
