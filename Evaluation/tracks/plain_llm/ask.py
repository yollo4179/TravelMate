"""우리 앱 대신 LLM에게 바로 서울의 갈 곳을 묻는다. 웹 검색을 쓰는 쪽과 쓰지 않는 쪽에 같은 지시문을 준다.

사용법: python -m Evaluation.tracks.plain_llm.ask <questions.jsonl> <PLAIN|WEB> <출력 jsonl> <이 실행의 비용 한도($)>
키는 .env.evaluation.json에서 읽고 어디에도 적지 않는다. 이미 답이 있는 질문은 건너뛴다.
"""
import json
import sys
import time
import urllib.request
from enum import StrEnum
from pathlib import Path
from typing import Any

SETTINGS = Path(".env.evaluation.json")
INSTRUCTIONS = (
    "너는 서울 여행 장소를 추천한다. 질문에 맞는 서울의 장소를 최대 3곳 고르고, 곳마다 추천 이유를 한두 문장으로 적어라. "
    "실제로 있고 지금 갈 수 있는 곳만 적어라. 확신이 없으면 3곳보다 적게 적거나 비워도 된다."
)
INPUT_PRICE, CACHED_INPUT_PRICE, OUTPUT_PRICE = 0.75e-6, 0.075e-6, 4.5e-6
SEARCH_PRICE = 0.01
MAX_SEARCHES = 2
PLACE = {"name": {"type": "string"}, "reason": {"type": "string"}, "sources": {"type": "array", "items": {"type": "string"}}}
ANSWER = {
    "type": "object",
    "properties": {"places": {"type": "array", "maxItems": 3, "items": {
        "type": "object", "properties": PLACE, "required": list(PLACE), "additionalProperties": False,
    }}},
    "required": ["places"],
    "additionalProperties": False,
}


class Side(StrEnum):
    PLAIN = "PLAIN"
    WEB = "WEB"


EXTRA: dict[Side, dict[str, Any]] = {
    Side.PLAIN: {},
    Side.WEB: {
        "tools": [{"type": "web_search", "search_context_size": "medium", "user_location": {"type": "approximate", "country": "KR", "city": "Seoul", "timezone": "Asia/Seoul"}}],
        "tool_choice": "required",
        "max_tool_calls": MAX_SEARCHES,
        "include": ["web_search_call.action.sources"],
    },
}
SOURCES = {Side.PLAIN: "sources는 비워라.", Side.WEB: "웹에서 찾아보고, sources에 이유를 확인할 수 있는 페이지 주소를 적어라."}


def request_body(question: str, side: Side, model: str) -> dict[str, Any]:
    return {
        "model": model,
        "instructions": f"{INSTRUCTIONS} {SOURCES[side]}",
        "input": question,
        "reasoning": {"effort": "none"},
        "max_output_tokens": 2048,
        "store": False,
        "text": {"format": {"type": "json_schema", "name": "places_v1", "strict": True, "schema": ANSWER}},
        **EXTRA[side],
    }


def cost(response: dict[str, Any]) -> float:
    usage = response["usage"]
    cached = usage.get("input_tokens_details", {}).get("cached_tokens", 0)
    searches = sum(item["type"] == "web_search_call" for item in response["output"])
    return (usage["input_tokens"] - cached) * INPUT_PRICE + cached * CACHED_INPUT_PRICE + usage["output_tokens"] * OUTPUT_PRICE + searches * SEARCH_PRICE


def main(questions: Path, side: Side, results: Path, limit: float) -> None:
    settings = json.loads(SETTINGS.read_text(encoding="utf-8"))
    rows = [json.loads(line) for line in results.read_text(encoding="utf-8").splitlines()] if results.exists() else []
    answered, spent = {row["id"] for row in rows}, sum(row["cost"] for row in rows)
    for question in map(json.loads, questions.read_text(encoding="utf-8").splitlines()):
        if question["id"] in answered:
            continue
        if spent >= limit:
            raise SystemExit(f"비용 한도에서 멈춤: ${spent:.3f}")
        body = request_body(question["query"], side, settings["EVAL_OPENAI_MODEL"])
        request = urllib.request.Request(
            f"{settings['EVAL_OPENAI_BASE_URL']}/responses",
            json.dumps(body).encode(),
            {"Content-Type": "application/json", "Authorization": f"Bearer {settings['EVAL_OPENAI_API_KEY']}"},
        )
        started = time.perf_counter()
        with urllib.request.urlopen(request, timeout=180) as reply:
            response = json.load(reply)
        seconds = round(time.perf_counter() - started, 2)
        spent += (paid := cost(response))
        row = {"id": question["id"], "query": question["query"], "side": side, "seconds": seconds, "cost": paid, "request": body, "response": response}
        with results.open("a", encoding="utf-8", newline="\n") as file:
            file.write(json.dumps(row, ensure_ascii=False) + "\n")
        print(question["id"], response["status"], seconds, f"${paid:.4f}", flush=True)
    print(f"모두 ${spent:.3f}")


if __name__ == "__main__":
    main(Path(sys.argv[1]), Side(sys.argv[2]), Path(sys.argv[3]), float(sys.argv[4]))
