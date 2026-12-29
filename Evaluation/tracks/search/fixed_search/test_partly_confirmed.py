from partly_confirmed import unchanged

RUN = "e066f96e-ab03-4668-b689-ded39b19c62"


def row(place_id: int, run: str) -> dict[str, object]:
    result = {
        "items": [{"placeId": place_id, "evidenceId": f"{RUN}{run}:E1-1"}],
        "placeNotes": [], "dialogue": None, "unconfirmed": None, "location": None, "termination": None,
    }
    return {"job": {"result": result}}


def test_only_the_ids_made_in_each_run_are_ignored() -> None:
    assert unchanged(row(1, "0"), row(1, "1"))
    assert not unchanged(row(1, "0"), row(2, "0"))
