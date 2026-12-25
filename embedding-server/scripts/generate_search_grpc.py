"""Spring 쪽 proto에서 검색 gRPC 파이썬 코드를 다시 만든다.

사용: python scripts/generate_search_grpc.py [출력 폴더]   (grpcio-tools 필요)
protoc는 import 경로를 proto 위치로 정하므로, proto를 임시 app/search_grpc/ 아래에 두고 생성해
만들어진 코드가 `from app.search_grpc import recommendation_pb2`로 서로를 찾게 한다.
"""
from __future__ import annotations

from pathlib import Path
import shutil
import sys
import tempfile

from grpc_tools import protoc

ROOT = Path(__file__).resolve().parents[1]
PROTO = ROOT.parent / "Server/TravelMate/src/main/proto/travelmate/search/v1/recommendation.proto"
PACKAGE = Path("app/search_grpc")


def generate(output_root: Path) -> None:
    with tempfile.TemporaryDirectory() as include_root:
        staged = Path(include_root) / PACKAGE / PROTO.name
        staged.parent.mkdir(parents=True)
        shutil.copyfile(PROTO, staged)
        status = protoc.main([
            "protoc",
            f"-I{include_root}",
            f"--python_out={output_root}",
            f"--grpc_python_out={output_root}",
            str(staged),
        ])
    if status != 0:
        raise SystemExit(f"protoc failed with status {status}")


if __name__ == "__main__":
    generate(Path(sys.argv[1]) if len(sys.argv) > 1 else ROOT)
