-- 넣은 자료와 원래 있던 장소를 맞춘다. import-places.sh가 실행한다.
SET search_path = public;
-- 원래 있던 장소는 일정이 가리킬 수 있어 지우지 않는다. 검색 DB에서 이미 빠져 있는 곳들이라 상태와 버전을 그에 맞춘다.
UPDATE places p SET
    status = 'INACTIVE',
    content_version = p.content_version + 1,
    tour_content_id = CASE WHEN EXISTS (SELECT 1 FROM places kept WHERE kept.tour_content_id = previous.tour_content_id)
                           THEN NULL ELSE previous.tour_content_id END
FROM previous_places previous WHERE previous.id = p.id;
ALTER TABLE places ENABLE TRIGGER USER;
SELECT setval('places_id_seq', (SELECT max(id) FROM places)), setval('place_programs_program_id_seq', (SELECT max(program_id) FROM place_programs));
-- 메시지 표를 만들 때 쌓인 옛 장소 알림. 검색 DB에 이미 반영된 내용이라 보내지 않고, 보낸 것으로 적어 둔다.
UPDATE place_change_outbox SET published_at = now() WHERE published_at IS NULL;
