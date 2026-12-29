from must_prefer import Outcome, score

WANT = {
    "conditions": [
        {"said": "감기 기운이 있어서", "level": "MUST"},
        {"said": "음악을 듣고 싶어", "level": "PREFER"},
    ],
    "allowed": ["비싸도 괜찮으니까"],
}


def outcomes(*parts: tuple[str, str], missed: tuple[str, ...] = ()) -> list[Outcome]:
    found = [{"said": said, "text": said, "label": said, "level": level} for said, level in parts]
    split = {"split": {"parts": {"조건": found}}, "answer": {"missedMusts": [{"said": said, "text": said} for said in missed]}}
    return score(WANT, split)[0]


def test_each_kind_of_mistake_is_told_apart() -> None:
    assert outcomes(("감기 기운이 있어서", "MUST"), ("음악을 듣고", "PREFER")) == [Outcome.RIGHT, Outcome.RIGHT]
    assert outcomes(("감기 기운", "PREFER"), ("음악을 듣고", "MUST")) == [Outcome.MUST_AS_PREFER, Outcome.PREFER_AS_MUST]
    assert outcomes(("음악을 듣고", "PREFER"), ("비싸도 괜찮으니까", "PREFER")) == [Outcome.MISSED, Outcome.RIGHT, Outcome.ALLOWED_COUNTED]
    assert outcomes(("음악을 듣고", "PREFER"), missed=("감기 기운",)) == [Outcome.RIGHT, Outcome.RIGHT]
    assert score(WANT, None)[0] == [Outcome.UNSPLIT, Outcome.UNSPLIT]
