-- 확인이 끝난 장소 자료를 넣기 전에 자리를 비운다. import-places.sh가 자료, places-after-import.sql과 한 트랜잭션으로 실행한다.
SET search_path = public;
LOCK TABLE places IN ACCESS EXCLUSIVE MODE;
DO $$ BEGIN
    IF EXISTS (SELECT 1 FROM place_closures) OR EXISTS (SELECT 1 FROM legal_districts) THEN
        RAISE EXCEPTION '장소 자료가 이미 들어 있습니다';
    END IF;
END $$;
-- 검색 DB는 따로 바꾸므로 여기서 넣는 장소는 변경 알림을 만들지 않는다.
ALTER TABLE places DISABLE TRIGGER USER;
CREATE TEMP TABLE previous_places AS SELECT id, tour_content_id FROM places;
-- contentid는 한 장소만 가질 수 있어, 같은 관광지가 새 번호로 들어오도록 잠시 비운다.
UPDATE places SET tour_content_id = NULL;
