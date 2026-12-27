"""같은 요청을 설정만 바꿔 OpenAI에 보내고, 답·토큰·시간·비용을 남긴다. 저장된 답은 다시 쓰지 않는다."""
import hashlib
import json
import threading
import time
import urllib.error
import urllib.request
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

URL = "https://api.openai.com/v1/responses"
UNSENT = object()
NO_CREDIT = ("insufficient_quota", "credit_balance_exhausted", "billing_hard_limit_reached")


class Stopped(Exception):
    """비용 한도에 닿았거나 크레딧이 없어 더 부르지 않는다."""


@dataclass(frozen=True)
class Price:
    """100만 토큰당 달러. https://developers.openai.com/api/docs/pricing.md (2026-12-27, Standard)"""

    fresh: float
    cached: float
    cache_write: float
    output: float

    def cost(self, usage: dict[str, Any]) -> float:
        details = usage["input_tokens_details"]
        cached, written = details["cached_tokens"], details.get("cache_write_tokens", 0)
        fresh = usage["input_tokens"] - cached - written
        return (fresh * self.fresh + cached * self.cached + written * self.cache_write + usage["output_tokens"] * self.output) / 1e6

    def largest(self, body: dict[str, Any]) -> float:
        # 답을 못 받으면 쓴 토큰을 모른다. 한글 한 글자를 1토큰으로 넉넉히 잡는다.
        return (len(json.dumps(body, ensure_ascii=False)) * self.cache_write + body["max_output_tokens"] * self.output) / 1e6


MINI = Price(0.75, 0.075, 0.75, 4.50)
LUNA = Price(0.10, 0.01, 0.125, 0.50)


@dataclass(frozen=True)
class ModelSetting:
    name: str
    model: str
    effort: str
    price: Price
    # None이면 원래 요청의 temperature를 그대로 두고, UNSENT면 뺀다.
    temperature: Any = None

    def apply(self, body: dict[str, Any]) -> dict[str, Any]:
        changed = {**body, "model": self.model, "reasoning": {"effort": self.effort}, "stream": False}
        if self.temperature is UNSENT:
            changed.pop("temperature", None)
        elif self.temperature is not None:
            changed["temperature"] = self.temperature
        return changed


@dataclass
class Ledger:
    path: Path
    limit: float
    total: float = 0.0
    stopped: bool = False
    lock: threading.Lock = field(default_factory=threading.Lock)

    def __post_init__(self) -> None:
        if self.path.exists():
            self.total = sum(json.loads(line)["cost"] for line in self.path.read_text(encoding="utf-8").splitlines())

    def reserve(self, amount: float) -> None:
        with self.lock:
            if self.stopped or self.total + amount > self.limit:
                self.stopped = True
                raise Stopped(f"${self.total:.4f}")
            self.total += amount

    def settle(self, reserved: float, cost: float, label: str) -> None:
        with self.lock:
            self.total += cost - reserved
            with self.path.open("a", encoding="utf-8", newline="\n") as file:
                file.write(json.dumps({"label": label, "cost": cost}, ensure_ascii=False) + "\n")


def digest(value: Any) -> str:
    return hashlib.sha256(json.dumps(value, sort_keys=True, ensure_ascii=False).encode()).hexdigest()


def text_of(response: dict[str, Any]) -> str:
    return "".join(part["text"] for item in response["output"] for part in item.get("content") or [] if part["type"] == "output_text")


def call(key: str, setting: ModelSetting, original: dict[str, Any], ledger: Ledger, label: str) -> dict[str, Any]:
    body = setting.apply(original)
    reserved = setting.price.largest(body)
    ledger.reserve(reserved)
    row: dict[str, Any] = {
        "setting": setting.name,
        "sent": {name: body.get(name, "보내지 않음") for name in ("model", "reasoning", "temperature")},
        "inputSha256": digest(original),
    }
    request = urllib.request.Request(URL, json.dumps(body).encode(), {"Authorization": f"Bearer {key}", "Content-Type": "application/json"})
    started = time.perf_counter()
    try:
        with urllib.request.urlopen(request, timeout=120) as reply:
            response = json.load(reply)
    except urllib.error.HTTPError as error:
        detail = json.loads(error.read() or b"{}").get("error") or {}
        ledger.settle(reserved, 0.0, label)
        if detail.get("code") in NO_CREDIT:
            ledger.stopped = True
        return row | {"error": f"{error.code} {detail.get('code')} {detail.get('message')}"}
    except OSError as error:
        ledger.settle(reserved, reserved, label + " 끊김")
        return row | {"error": type(error).__name__}
    seconds = time.perf_counter() - started
    cost = setting.price.cost(response["usage"])
    ledger.settle(reserved, cost, label)
    row |= {
        "ms": round(seconds * 1000),
        "cost": cost,
        "usage": response["usage"],
        "answered": {name: response.get(name) for name in ("model", "reasoning", "temperature", "status")},
    }
    if response["status"] != "completed":
        return row | {"error": f"status {response['status']} {response.get('incomplete_details')}"}
    return row | {"text": text_of(response)}


def api_key(root: Path) -> str:
    return json.loads((root / ".env.evaluation.json").read_text(encoding="utf-8"))["EVAL_OPENAI_API_KEY"]
