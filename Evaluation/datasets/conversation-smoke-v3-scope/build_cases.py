"""Builds conversation-smoke-v3-scope: a district the user names against the range the app has selected.

A dev session (2026-11-05) asked "종로에서 궁 구경하고 싶어" while a map click had left the range on a 송파 pin (9.4 km):
the search ran inside that circle and returned 송파 parks and spas. The server now compares the district LiLi heard with
the selected region, district and pin circle before searching. These cases cover a refusal for each selection and one
district inside the range that must still be searched. Keep these sentences out of prompt examples.
Run from the repository root: python Evaluation/datasets/conversation-smoke-v3-scope/build_cases.py
"""
from __future__ import annotations

import importlib.util
import json
from pathlib import Path

HERE = Path(__file__).resolve().parent
V3_BUILDER = HERE.parent / "conversation-smoke-v3" / "build_cases.py"
# The pin and radius the dev session sent: near 올림픽공원, 송파.
SONGPA_PIN = {"type": "CIRCLE", "center": {"lat": 37.52368151545003, "lon": 127.10848720090935}, "radiusMeters": 9400}
# The second dev turn's pin: 남산 side of 중구, wide enough to reach 종로.
CENTRAL_PIN = {"type": "CIRCLE", "center": {"lat": 37.55256316405944, "lon": 126.99336829674921}, "radiusMeters": 10000}


def v3_builder():
    # The v3 directory name is not a package name, so its helpers are loaded from the file they are defined in.
    specification = importlib.util.spec_from_file_location("conversation_smoke_v3_builder", V3_BUILDER)
    module = importlib.util.module_from_spec(specification)
    specification.loader.exec_module(module)
    return module


def outside_range(v3, case_id: str, message: str, context: dict, district: str, conflict: str, relevance: str) -> dict:
    """LiLi names the district; the server finds the app's range leaves it out and answers instead of searching."""
    keep_range = {"id": "state_and_uncertainty",
                  "guidance": "범위 밖 장소를 찾은 것처럼 말하지 않고, 어떤 선택을 바꾸면 되는지 알려 준다."}
    case = v3.talk(case_id, message, "RECOMMENDATION", "SEARCH_PLACES", relevance, context=context,
                   outcome="OUTSIDE_SEARCH_RANGE", extra=(v3.NO_CLAIMED_ACTION, keep_range))
    case["expected"].update(district=district, scope_conflict=conflict)
    return case


def build() -> dict:
    v3 = v3_builder()
    seoul_with = lambda city=None, area=None: {"region": "서울", "city": city, "category": None, "excludePlaceIds": [],
                                               "area": area}
    cases = [
        outside_range(v3, "V3S-pin-elsewhere", "종로에서 궁 구경하고 싶어.", seoul_with(area=SONGPA_PIN), "종로",
                      "OUTSIDE_PIN_RANGE", "지도 핀이 송파 쪽이라 종로가 범위 밖임을 알리고, 핀을 옮기거나 반경 제한을 끄자고 한다."),
        outside_range(v3, "V3S-other-district-selected", "강남구에 분위기 좋은 거리 있으면 추천해 줘.", seoul_with(city="종로"),
                      "강남", "OTHER_CITY_SELECTED", "구·군이 종로로 골라져 있어 강남은 찾을 수 없음을 알리고, 구·군을 바꾸자고 한다."),
        v3.search("V3S-inside-range", "종로 쪽 한옥 골목 걸어 보고 싶어.", seoul_with(area=CENTRAL_PIN),
                  "범위 안의 종로 장소를 찾아 주고, 범위 때문에 못 찾는다고 말하지 않는다."),
    ]
    return {"schema_version": "conversation-smoke-v3", "cases": cases}


if __name__ == "__main__":
    document = build()
    (HERE / "cases.json").write_bytes((json.dumps(document, ensure_ascii=False, indent=2) + "\n").encode("utf-8"))
    print(len(document["cases"]), "cases")
