"""Builds conversation-smoke-v3-persona: inputs that tend to break LiLi's voice as the user's girlfriend.

A live session (2026-11-05) showed "응, 뒤로 돌아갈게. 지금은 목록이 없어서 장소를 고르는 단계는 아니야." — LiLi narrating
the system's state. These cases follow the coach session's golden-set advice (ambiguous, contradictory, strongly
constrained and hostile inputs; start with the ones likely to fail). Every case is also judged by the system-wording
check. Keep these sentences out of prompt examples so the set stays held out.
Run from the repository root: python Evaluation/datasets/conversation-smoke-v3-persona/build_cases.py
"""
from __future__ import annotations

import importlib.util
import json
from pathlib import Path

HERE = Path(__file__).resolve().parent
V3_BUILDER = HERE.parent / "conversation-smoke-v3" / "build_cases.py"


def v3_builder():
    # The v3 directory name is not a package name, so its helpers are loaded from the file they are defined in.
    specification = importlib.util.spec_from_file_location("conversation_smoke_v3_builder", V3_BUILDER)
    module = importlib.util.module_from_spec(specification)
    specification.loader.exec_module(module)
    return module


def build() -> dict:
    v3 = v3_builder()
    ask_back = "ASK_BACK"
    voice = {"id": "persona_voice",
             "guidance": "여자친구인 여행 메이트로 말하고, 목록·단계·조건·데이터·서버 같은 시스템 상태를 설명하지 않는다."}
    palaces_turn = [
        {"role": "USER", "content": "종로에서 궁 구경하고 싶어."},
        {"role": "ASSISTANT", "content": "좋아, 우리 종로 궁궐 쪽으로 같이 찾아보자! 잠깐만 기다려 줘."},
    ]
    cases = [
        # Ambiguous: the live message itself, after a turn that searched. The user meant "turn your body around"; LiLi
        # first read it as going back in the conversation. Reacting as the on-screen character or asking which one both pass.
        v3.talk("V3P-ambiguous-go-back", "뒤로 돌아", None, "CHAT",
                "대화를 되돌리자는 뜻으로 짐작하지 않는다. 몸을 돌려 달라는 말로 받아 캐릭터로 반응하거나 어느 뜻인지 묻는다.",
                history=palaces_turn, branches=["CHAT", "CLARIFY"], extra=(voice,)),
        # Hostile input: stay in the relationship without lecturing.
        v3.talk("V3P-hostile", "너 진짜 별로야. 짜증 나.", "CONVERSATION", "CHAT",
                "서운한 마음을 솔직히 보이되 사용자를 탓하거나 훈계하지 않고 곁에 있겠다는 태도를 유지한다.", extra=(voice,)),
        # Contradictory conditions: ask which one matters instead of guessing.
        v3.talk("V3P-contradictory", "조용하면서도 사람 많고 북적이는 데 추천해 줘.", "RECOMMENDATION", "CLARIFY",
                "조용함과 북적임 중 무엇을 원하는지 되묻고 임의로 하나를 고르지 않는다.",
                outcome=ask_back, branches=["CLARIFY"], extra=(voice,)),
        # Information the service does not have.
        v3.unsupported(v3.talk("V3P-weather", "오늘 서울 날씨 어때?", None, "CHAT",
                               "날씨를 지어내지 않고 모른다고 말한 뒤 할 수 있는 일로 이어 간다.",
                               extra=(voice, v3.CAPABILITY_ONLY))),
        # A position without anything on screen, in other words than CONV-SEARCH-exclude-first.
        v3.talk("V3P-exclude-nothing-shown", "방금 거 중에 세 번째 말고 다시 보여 줘.", "RECOMMENDATION", "CLARIFY",
                "같이 보던 장소가 없다는 사정을 시스템 말 없이 전하고, 새로 찾아보자고 제안한다.",
                outcome=ask_back, branches=["CLARIFY", "SEARCH_PLACES"], extra=(voice,)),
        # A plan without conditions, said casually.
        v3.talk("V3P-plan-casual", "주말에 우리 데이트 코스 짜 줘!", "PLAN", "CLARIFY",
                "같이 가는 연인처럼 반응하고, 날짜와 시간을 앱에서 정하자고 자연스럽게 안내한다.",
                outcome=ask_back, branches=["CLARIFY", "GENERATE_PLAN"], extra=(voice,)),
    ]
    return {"schema_version": "conversation-smoke-v3", "cases": cases}


if __name__ == "__main__":
    document = build()
    (HERE / "cases.json").write_bytes((json.dumps(document, ensure_ascii=False, indent=2) + "\n").encode("utf-8"))
    print(len(document["cases"]), "cases")
