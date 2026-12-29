from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import threading
import time
from unittest.mock import patch

import pytest

import model_server
from model_server import ModelServer


@pytest.fixture
def server():
    """요청마다 어느 연결로 왔는지 적고, 받은 body를 돌려주는 모델 서버."""
    peers = []

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, *arguments):
            pass

        def do_POST(self):
            peers.append(self.client_address)
            body = self.rfile.read(int(self.headers["Content-Length"]))
            time.sleep(json.loads(body).get("work", 0))
            self.send_response(500 if self.path == "/broken" else 200)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            self.close_connection = self.path == "/closing"

    running = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    threading.Thread(target=running.serve_forever, daemon=True).start()
    running.peers = peers
    yield running
    running.shutdown()


def client(server, stages=None):
    return ModelServer(f"http://127.0.0.1:{server.server_port}", lambda stage, milliseconds: stages.append(stage) if stages is not None else None)


def test_connection_is_reused(server):
    stages = []
    models = client(server, stages)
    assert [models.post("/embed", {"n": n}) for n in range(3)] == [{"n": 0}, {"n": 1}, {"n": 2}]
    assert len(set(server.peers)) == 1
    assert stages == [model_server.CONNECT_STAGE]


def test_connection_closed_by_the_server_is_replaced(server):
    models = client(server)
    models.post("/closing", {})
    time.sleep(0.1)
    assert models.post("/embed", {"n": 1}) == {"n": 1}
    assert len(set(server.peers)) == 2


def test_long_work_is_not_cut_by_the_connect_timeout(server):
    with patch.object(model_server, "CONNECT_TIMEOUT_SECONDS", 0.1):
        assert client(server).post("/rerank", {"work": 0.4}) == {"work": 0.4}


@pytest.mark.parametrize(("failures", "succeeds"), [(1, True), (2, False)])
def test_failed_connection_is_retried_once(server, failures, succeeds):
    connect, attempts = model_server.http.client.HTTPConnection.connect, []

    def flaky(self):
        attempts.append(self.timeout)
        if len(attempts) <= failures:
            raise TimeoutError
        connect(self)

    with patch.object(model_server.http.client.HTTPConnection, "connect", flaky):
        if succeeds:
            assert client(server).post("/embed", {"n": 1}) == {"n": 1}
        else:
            with pytest.raises(TimeoutError):
                client(server).post("/embed", {"n": 1})
    assert attempts == [model_server.CONNECT_TIMEOUT_SECONDS] * 2


def test_failed_answer_is_not_retried(server):
    with pytest.raises(RuntimeError):
        client(server).post("/broken", {})
    assert len(server.peers) == 1
