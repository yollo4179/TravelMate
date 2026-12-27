import ask_through


def job(**result):
    return {"job": {"result": result}, "turn": {"data": {"jobId": "1"}}, "message": ""}


def test_every_question_back_is_answered_once_and_recorded(monkeypatch):
    replies = iter([
        job(location={"status": "NEED_LOCATION"}),
        job(items=[], location={"status": "OK", "widerRadiusMeters": 2000}),
        job(items=[], location={"status": "OK", "widerRadiusMeters": 3000}),
    ])
    sent = []
    monkeypatch.setattr(ask_through, "send", lambda message, history, location, token: sent.append(location) or next(replies))
    steps = ask_through.ask("공원", {"NEED_LOCATION": {"latitude": 1.0, "longitude": 2.0, "name": "역"}}, "")
    assert [step.get("asked") for step in steps] == ["NEED_LOCATION", "WIDER", None]
    assert sent[1]["current"] == sent[2]["current"] == {"latitude": 1.0, "longitude": 2.0}
    assert sent[2]["radiusMeters"] == 2000


def test_a_recommendation_needs_no_wider_search():
    assert ask_through.asked_for(job(items=[{"name": "공원"}], location={"status": "OK", "widerRadiusMeters": 2000})) is None
