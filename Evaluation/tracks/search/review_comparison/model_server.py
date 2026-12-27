"""떠 있는 모델 서버(/embed, /rerank)를 연결을 다시 쓰며 부른다."""
from __future__ import annotations

from collections import deque
from collections.abc import Callable
import http.client
import json
import select
import time
from typing import Any
from urllib.parse import urlsplit

CONNECT_TIMEOUT_SECONDS = 2
# 연결된 뒤의 계산은 오래 걸릴 수 있어 연결 제한과 따로 둔다.
RESPONSE_TIMEOUT_SECONDS = 300
CONNECT_ATTEMPTS = 2
CONNECT_STAGE = "model_server.connect"


class ModelServer:
    """여러 작업 스레드가 함께 쓴다. deque의 append와 pop은 스레드에 안전하다.

    record_stage: 새로 연결할 때마다 단계 이름과 걸린 밀리초를 받는다.
    """

    def __init__(self, url: str, record_stage: Callable[[str, float], None]) -> None:
        address = urlsplit(url)
        self._host, self._port = address.hostname, address.port
        self._record_stage = record_stage
        self._idle: deque[http.client.HTTPConnection] = deque()

    def post(self, path: str, body: dict[str, Any]) -> dict[str, Any]:
        connection = self._reusable() or self._connect()
        try:
            connection.request("POST", path, json.dumps(body).encode(), {"Content-Type": "application/json"})
            response = connection.getresponse()
            content = response.read()
        except BaseException:
            connection.close()
            raise
        self._idle.append(connection)
        if response.status != http.client.OK:
            raise RuntimeError(f"모델 서버 응답 {response.status}: {path}")
        return json.loads(content)

    def _reusable(self) -> http.client.HTTPConnection | None:
        while self._idle:
            try:
                connection = self._idle.pop()
            except IndexError:
                return None
            # 서버가 쉬는 연결을 먼저 닫으면 읽을 것(연결 끝)이 생긴다. 그 연결로 보내면 요청이 실패한다.
            if connection.sock and not select.select([connection.sock], [], [], 0)[0]:
                return connection
            connection.close()
        return None

    def _connect(self) -> http.client.HTTPConnection:
        for attempt in range(1, CONNECT_ATTEMPTS + 1):
            connection = http.client.HTTPConnection(self._host, self._port, timeout=CONNECT_TIMEOUT_SECONDS)
            started_at = time.perf_counter()
            try:
                connection.connect()
            except OSError:
                connection.close()
                if attempt == CONNECT_ATTEMPTS:
                    raise
            else:
                connection.sock.settimeout(RESPONSE_TIMEOUT_SECONDS)
                return connection
            finally:
                self._record_stage(CONNECT_STAGE, (time.perf_counter() - started_at) * 1000)
        raise AssertionError("도달하지 않는다")
