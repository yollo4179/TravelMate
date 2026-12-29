"""앱과 OpenAI 사이에 서서 60개 질문의 검색 문장과 조건 문구를 고정한다. 앱의 규칙, 기준값, 프롬프트는 그대로 쓴다.

사용법: python -I replay_proxy.py <queries.jsonl> <출력 폴더> <비용 한도($)> <판정 답 저장 파일>
판정 답 저장 파일을 전과 후 실행에 똑같이 주면, 입력이 같은 판정은 다시 부르지 않고 같은 답을 쓴다.
"""
import hashlib
import json
import sys
import threading
import urllib.error
import urllib.request
from collections.abc import Callable
from dataclasses import dataclass, field
from enum import StrEnum
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any, Protocol

PORT = 18080
OPENAI = "https://api.openai.com"
INPUT_PRICE = 0.75e-6
CACHED_INPUT_PRICE = 0.075e-6
OUTPUT_PRICE = 4.5e-6
NO_LOCATION = {
    "semantic_query": "가볼 만한 곳",
    "location": {"type": "NONE", "name": None, "city": None},
    "range": {"distance_meters": None, "walk_minutes": None, "travel_mode": None, "phrase": None},
    "exclude_place_names": [],
}
# 설명은 추천할 곳을 바꾸지 않는다. 비워 두면 앱이 근거 원문을 그대로 인용한다.
NO_EXPLANATION = {"facts": [], "talk": {"text": "같이 볼까?", "emotion": "GUIDING"}}


class Output(StrEnum):
    ROUTER = "lili_router_v1"
    LOCATION = "location_query_v1"
    BODY_CONDITION = "body_condition_v4"
    BODY_GUIDE = "body_condition_v2"
    JUDGMENT = "recommendation_judgment_v1"
    SUPPORT_CHECK = "second_judgment"
    CONDITION_LEVELS = "condition_levels_v2"
    OPPOSING_EVIDENCE = "opposing_evidence_v1"
    EXPLANATION = "recommendation_explanation_v2"


class LimitReached(Exception):
    pass


@dataclass
class Ledger:
    """실제로 보낸 호출의 비용을 적고, 한도를 넘으면 더 보내지 않게 한다."""

    path: Path
    limit: float
    total: float = 0.0
    lock: threading.Lock = field(default_factory=threading.Lock)

    def require_budget(self) -> None:
        if self.total >= self.limit:
            raise LimitReached

    def record(self, output: str, usage: dict[str, Any]) -> None:
        with self.lock:
            cached = usage.get("input_tokens_details", {}).get("cached_tokens", 0)
            self.total += (usage["input_tokens"] - cached) * INPUT_PRICE + cached * CACHED_INPUT_PRICE + usage["output_tokens"] * OUTPUT_PRICE
            append(self.path, {"output": output, "input": usage["input_tokens"], "cached": cached, "outputTokens": usage["output_tokens"], "total": self.total})


Send = Callable[[dict[str, Any]], str]


class Responder(Protocol):
    def is_applicable(self, output: str) -> bool: ...

    def execute(self, body: dict[str, Any], send: Send) -> str: ...


def append(path: Path, row: dict[str, Any]) -> None:
    with path.open("a", encoding="utf-8", newline="\n") as file:
        file.write(json.dumps(row, ensure_ascii=False) + "\n")


def user_input(body: dict[str, Any]) -> dict[str, Any]:
    return json.loads(body["input"][-1]["content"])


def stream_of(answer: dict[str, Any]) -> str:
    text = json.dumps(answer, ensure_ascii=False)
    completed = {
        "type": "response.completed",
        "response": {
            "status": "completed",
            "output": [{"type": "message", "role": "assistant", "content": [{"type": "output_text", "text": text}]}],
            "usage": {"input_tokens": 0, "output_tokens": 0, "output_tokens_details": {"reasoning_tokens": 0}, "input_tokens_details": {"cached_tokens": 0}},
        },
    }
    delta = {"type": "response.output_text.delta", "delta": text}
    return "".join(f"event: {event['type']}\ndata: {json.dumps(event, ensure_ascii=False)}\n\n" for event in (delta, completed))


def completed_response(stream: str) -> dict[str, Any]:
    # 일정 초안은 스트리밍하지 않아 답 하나가 그대로 온다.
    if stream.lstrip().startswith("{"):
        return json.loads(stream)
    events = (json.loads(line[5:]) for line in stream.splitlines() if line.startswith("data:") and line[5:].strip() != "[DONE]")
    return next(event["response"] for event in events if event.get("type") == "response.completed")


def answer_of(stream: str) -> dict[str, Any]:
    output = completed_response(stream)["output"]
    return json.loads("".join(part["text"] for item in output for part in item.get("content") or [] if part["type"] == "output_text"))


class FixedAnswer:
    def __init__(self, output: Output, answer: Callable[[dict[str, Any]], dict[str, Any]]) -> None:
        self.output = output
        self.answer = answer

    def is_applicable(self, output: str) -> bool:
        return output == self.output

    def execute(self, body: dict[str, Any], send: Send) -> str:
        return stream_of(self.answer(user_input(body)))


class SavedAnswers:
    """실제 답을 파일에 남기고, 같은 열쇠로 다시 물으면 부르지 않고 그 답을 쓴다."""

    def __init__(self, path: Path) -> None:
        self.path = path
        lines = path.read_text(encoding="utf-8").splitlines() if path.exists() else []
        self.answers: dict[str, str] = {row["key"]: row["stream"] for row in map(json.loads, lines)}

    def for_body(self, body: dict[str, Any], message: str, ask: Callable[[], str]) -> str:
        return self.get(hashlib.sha256(json.dumps(body, sort_keys=True, ensure_ascii=False).encode()).hexdigest(), message, ask)

    def get(self, key: str, message: str, ask: Callable[[], str]) -> str:
        if key not in self.answers:
            stream = ask()
            self.answers[key] = stream
            append(self.path, {"key": key, "message": message, "stream": stream})
        return self.answers[key]


class Router:
    """고정한 답이 없는 새 질문은 실제로 한 번 묻고, 다음 실행부터 그 답을 쓴다."""

    def __init__(self, routers: dict[str, dict[str, Any]], saved: SavedAnswers) -> None:
        self.routers = routers
        self.saved = saved

    def is_applicable(self, output: str) -> bool:
        return output == Output.ROUTER

    def execute(self, body: dict[str, Any], send: Send) -> str:
        message = user_input(body)["message"]
        if message in self.routers:
            return stream_of(self.routers[message])
        return self.saved.get(f"{Output.ROUTER}:{message}", message, lambda: send(body))


class RealAnswer:
    """실제 LLM에 그대로 보낸다."""

    def __init__(self, outputs: frozenset[Output]) -> None:
        self.outputs = outputs

    def is_applicable(self, output: str) -> bool:
        return output in self.outputs

    def execute(self, body: dict[str, Any], send: Send) -> str:
        return send(body)


class SavedAnswer:
    """입력이 같으면 앞 답을 다시 쓴다. 비용 한도를 0으로 주면 새로 부르는 일 없이 앞 실행을 되풀이한다."""

    def __init__(self, outputs: frozenset[Output], saved: SavedAnswers) -> None:
        self.outputs = outputs
        self.saved = saved

    def is_applicable(self, output: str) -> bool:
        return output in self.outputs

    def execute(self, body: dict[str, Any], send: Send) -> str:
        return self.saved.for_body(body, body["text"]["format"]["name"], lambda: send(body))


class FixedConditionJudgment:
    """조건 문구는 LLM이 판정하면서 스스로 쓴다. 프롬프트를 건드리지 않고 답의 형식에서 고정한 문구만 고르게 한다."""

    def __init__(self, conditions: dict[str, list[str]], saved: SavedAnswers) -> None:
        self.conditions = conditions
        self.saved = saved

    def is_applicable(self, output: str) -> bool:
        return output == Output.JUDGMENT

    def execute(self, body: dict[str, Any], send: Send) -> str:
        message = user_input(body)["message"]
        fixed = self.conditions.get(message)
        if fixed:
            body["text"]["format"]["schema"]["properties"]["conditions"] = {
                "type": "array",
                "minItems": len(fixed),
                "maxItems": len(fixed),
                "items": {"type": "string", "enum": fixed},
            }

        def ask() -> str:
            stream = send(body)
            if fixed and sorted(answer_of(stream)["conditions"]) != sorted(fixed):
                raise ValueError("고정한 조건과 다른 판정 답")
            return stream

        return self.saved.for_body(body, message, ask)


def responders(queries_path: Path, answers_path: Path) -> list[Responder]:
    queries = {row["query"]: row for row in map(json.loads, queries_path.read_text(encoding="utf-8").splitlines())}
    saved = SavedAnswers(answers_path)
    return [
        Router({query: row["router"] for query, row in queries.items() if "router" in row}, saved),
        FixedAnswer(Output.LOCATION, lambda user: NO_LOCATION),
        FixedAnswer(Output.EXPLANATION, lambda user: NO_EXPLANATION),
        FixedConditionJudgment({query: row["conditions"] for query, row in queries.items() if "conditions" in row}, saved),
        RealAnswer(frozenset({Output.SUPPORT_CHECK})),
        SavedAnswer(frozenset({Output.BODY_CONDITION, Output.BODY_GUIDE, Output.CONDITION_LEVELS, Output.OPPOSING_EVIDENCE}), saved),
    ]


def respond(registry: list[Responder], body: dict[str, Any], send: Send) -> str:
    output = body["text"]["format"]["name"]
    applicable = [responder for responder in registry if responder.is_applicable(output)]
    if len(applicable) != 1:
        raise ValueError(f"응답 방식은 하나만 골라야 합니다: {output}")
    return applicable[0].execute(body, send)


def handler(registry: list[Responder], ledger: Ledger, inputs_path: Path) -> type[BaseHTTPRequestHandler]:
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *arguments: Any) -> None:
            pass

        def do_POST(self) -> None:
            raw = self._body()
            # 토큰 수 확인은 무료라 그대로 보낸다.
            if not self.path.endswith("/responses"):
                return self._reply(200, "application/json", self._send(raw))
            body = json.loads(raw)

            def send(changed: dict[str, Any]) -> str:
                ledger.require_budget()
                stream = self._send(json.dumps(changed).encode())
                ledger.record(changed["text"]["format"]["name"], completed_response(stream)["usage"])
                return stream

            try:
                stream = respond(registry, body, send)
            except LimitReached:
                return self._reply(402, "application/json", "{}")
            append(inputs_path, {"path": self.path, "body": body})
            self._reply(200, "text/event-stream" if body.get("stream") else "application/json", stream)

        def _send(self, body: bytes) -> str:
            headers = {name: self.headers[name] for name in ("Authorization", "Content-Type") if self.headers.get(name)}
            with urllib.request.urlopen(urllib.request.Request(OPENAI + self.path, body, headers), timeout=120) as response:
                return response.read().decode()

        def _reply(self, status: int, content_type: str, text: str) -> None:
            encoded = text.encode()
            self.send_response(status)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(encoded)))
            self.end_headers()
            self.wfile.write(encoded)

        def _body(self) -> bytes:
            if self.headers.get("Content-Length"):
                return self.rfile.read(int(self.headers["Content-Length"]))
            chunks = []
            while size := int(self.rfile.readline().strip(), 16):
                chunks.append(self.rfile.read(size))
                self.rfile.readline()
            self.rfile.readline()
            return b"".join(chunks)

    return Handler


def main() -> None:
    queries_path, out, limit, answers_path = Path(sys.argv[1]), Path(sys.argv[2]), float(sys.argv[3]), Path(sys.argv[4])
    out.mkdir(parents=True, exist_ok=True)
    ledger = Ledger(out / "llm-cost.jsonl", limit)
    server = ThreadingHTTPServer(("127.0.0.1", PORT), handler(responders(queries_path, answers_path), ledger, out / "llm-inputs.jsonl"))
    server.serve_forever()


if __name__ == "__main__":
    main()
