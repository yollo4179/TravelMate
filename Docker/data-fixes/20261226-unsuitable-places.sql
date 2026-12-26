-- 관광 추천에 맞지 않는 14곳 비활성, 문화철도959 재활성(2026-12-26, 사용자 확인). 장소 DB 전용이며 검색 DB에는 변경 이벤트로 전달된다.
-- 실행: psql -v ON_ERROR_STOP=1 -f 이 파일   (20261226-merge-and-deactivate.sql을 적용한 뒤)
BEGIN;
CREATE TEMP TABLE unsuitable (name TEXT) ON COMMIT DROP;
INSERT INTO unsuitable VALUES
    ('이문원한의원'), ('한국의료관광비즈니스센터'), ('구로기계공구단지'), ('길음역롯데캐슬트윈골드상가'), ('양천나눔누리타운'),
    ('서울교통공사 고덕차량사업소'), ('뚝도 아리수 정수센터'), ('송파구자원순환공원'), ('YTN'), ('중앙고등학교'), ('육군사관학교'),
    ('2025 서울 카페&베이커리페어'), ('레일크루즈 해랑열차'), ('서해금빛열차');
DO $$ BEGIN
    IF (SELECT count(*) FROM unsuitable u JOIN places p ON p.name = u.name AND p.status = 'ACTIVE') <> 14
       OR NOT EXISTS (SELECT 1 FROM places WHERE name = '문화철도959' AND tour_content_id = '2592089' AND status = 'INACTIVE') THEN
        RAISE EXCEPTION '수정 대상과 실제 데이터가 다릅니다';
    END IF;
END $$;
INSERT INTO place_corrections (place_id, field, old_value, new_value, source)
SELECT p.id, 'status', p.status, 'INACTIVE', '관광 추천에 맞지 않음(사용자 확인)' FROM places p JOIN unsuitable u ON u.name = p.name;
UPDATE places p SET status = 'INACTIVE' FROM unsuitable u WHERE u.name = p.name;

-- TourAPI가 관광지를 지우고 문화시설로 다시 등록했다.
INSERT INTO place_corrections (place_id, field, old_value, new_value, source)
SELECT id, 'tour_content_id', tour_content_id, '4104559', 'TourAPI 재등록: 문화시설(신도림동)' FROM places WHERE name = '문화철도959';
UPDATE place_corrections SET new_value = 'ACTIVE', source = source || ' → 문화시설 4104559로 재등록돼 다시 활성'
WHERE field = 'status' AND place_id = (SELECT id FROM places WHERE name = '문화철도959');
UPDATE places SET tour_content_id = '4104559', status = 'ACTIVE' WHERE name = '문화철도959';
COMMIT;
