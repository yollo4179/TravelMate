# Spec Delta

## Purpose

근거가 있는 장소가 후보에 들고 그 근거 문장이 판단 단계까지 전달되게 한다.

## ADDED Requirements

### Requirement: 검색 방법 선택

검색은 `ROUTED`와 `ROUTED_AND_SPOKEN` 중 설정된 방법 하나를 사용하고 기본값은 `ROUTED`여야 한다 (SHALL).

#### Scenario: 기본 설정

- **WHEN** 검색 방법을 설정하지 않는다
- **THEN** 사용자의 원래 말을 보내지 않고 검색 문장으로 한 번만 찾아 기존과 같은 후보와 순서를 낸다

#### Scenario: 두 문장으로 찾기

- **WHEN** `ROUTED_AND_SPOKEN`이고 두 문장이 다르다
- **THEN** 같은 자격 필터로 각각 찾고 순위를 번갈아 합치며 겹친 장소는 먼저 나온 것만 남긴다

#### Scenario: 위치를 말한 질문

- **WHEN** 사용자의 말에 위치 이름이나 주변을 뜻하는 말이 있다
- **THEN** 검색 서버로 보내는 원래 말에서 그 말을 뺀다

### Requirement: 문장 후보 추출

명령은 이미 저장, 보류, 제외가 정해진 문장을 다시 내지 않고, 정리한 본문에 정확히 한 번 나오는 문장만 후보로 내며, 뺀 까닭별 수를 기록해야 한다 (SHALL). 명령이 저장 여부를 정해서는 안 된다 (MUST NOT).

#### Scenario: 이미 정한 문장

- **WHEN** 문장에 저장, 보류 또는 제외 결정이 있다
- **THEN** 후보에서 빼고 이미 정한 문장으로 센다

### Requirement: 문장 고르기의 독립성

문장은 측정에 쓰는 질문과 무관한 규칙으로 골라야 하며 후기 원문을 저장소에 커밋해서는 안 된다 (MUST NOT).

#### Scenario: 고른 기록을 남길 때

- **WHEN** 문장 고르기가 끝난다
- **THEN** 규칙, 저장한 주제별 수와 뺀 까닭별 수만 커밋한다

### Requirement: 켜기 전 확인

고친 검색은 `docs/evidence-recovery/CRITERIA.md`의 기준 8개를 모두 넘어야 유료 시험을 제안할 수 있다 (SHALL). Vincent의 결정 없이 기본값으로 켜서는 안 된다 (MUST NOT).

#### Scenario: 기준을 못 넘은 경우

- **WHEN** 기준 8개 중 하나라도 못 넘는다
- **THEN** 끈 채로 두고 기준별 결과를 그대로 보고한다
