-- 공식 자료로 확인한 휴관·가동 중단 기간(2026-12-26 확인). 장소 DB 전용이며 contentid로 찾는다.
-- 분수, 폭포처럼 닫는 시설이 장소의 전부인 곳은 WHOLE로 넣는다. 요일마다 쉬는 날은 넣지 않는다.
-- 먼저 Docker/migrations/20261227_place_closures.sql을 적용한다.
-- 실행: psql -v ON_ERROR_STOP=1 -f 이 파일   (다시 실행해도 결과가 같다)
BEGIN;
CREATE TEMP TABLE confirmed (
    tour_content_id TEXT, name TEXT, scope TEXT, facility TEXT, sentence_pattern TEXT,
    starts_on DATE, ends_on DATE, repeats_yearly BOOLEAN, source_url TEXT
) ON COMMIT DROP;
INSERT INTO confirmed VALUES
    ('126535', '남산서울타워', 'WHOLE', '전체', NULL, '2027-01-01', '2027-03-31', FALSE, 'https://english.visitkorea.or.kr/svc/contents/contentsView.do?vcontsId=88026'),
    ('1395270', '최순우 옛집', 'WHOLE', '전체', NULL, '2026-12-01', '2027-03-31', TRUE, 'https://www.sb.go.kr/tour/contents.do?key=88'),
    ('1366921', '광진교 8번가', 'WHOLE', '전체', NULL, '2026-12-01', '2028-02-29', TRUE, 'https://hangang.seoul.go.kr/www/contents/799.do?mid=726'),
    ('729167', '반포대교 달빛무지개분수', 'WHOLE', '분수', NULL, '2026-11-01', '2027-03-14', TRUE, 'https://hangang.seoul.go.kr/www/contents/856.do?mid=849'),
    ('729167', '반포대교 달빛무지개분수', 'WHOLE', '분수', NULL, '2026-11-01', '2027-03-31', TRUE, 'https://hangang.seoul.go.kr/www/contents/775.do?mid=506'),
    ('2733852', '여의도 물빛광장', 'WHOLE', '분수', NULL, '2026-11-01', '2027-03-31', TRUE, 'https://hangang.seoul.go.kr/www/contents/861.do?mid=854'),
    ('3452906', '홍제폭포', 'WHOLE', '인공폭포', NULL, '2026-11-01', '2027-03-31', TRUE, 'https://korean.visitseoul.net/nature/%ED%99%8D%EC%A0%9C%EC%B2%9C/KOP002287'),
    ('3575096', '한강 해치카', 'WHOLE', '전체', NULL, '2026-12-01', '2027-04-30', TRUE, 'https://hangang.seoul.go.kr/www/contents/663.do?mid=463'),
    ('3023349', '덕수궁 돈덕전', 'WHOLE', '전체', NULL, '2026-10-13', '2026-11-01', FALSE, 'https://royal.khs.go.kr/ROYAL/contents/R403000000.do?schM=view&schBcid=notice01&id=20261012160106203424'),
    ('970138', '반포한강공원', 'FACILITY', '달빛무지개분수', '분수|물을 뿜', '2026-11-01', '2027-03-14', TRUE, 'https://hangang.seoul.go.kr/www/contents/856.do?mid=849'),
    ('970138', '반포한강공원', 'FACILITY', '달빛무지개분수', '분수|물을 뿜', '2026-11-01', '2027-03-31', TRUE, 'https://hangang.seoul.go.kr/www/contents/775.do?mid=506'),
    ('1059479', '여의도한강공원', 'FACILITY', '물빛광장 분수', '^(?!.*요트마리나).*(분수|물빛광장)', '2026-11-01', '2027-03-31', TRUE, 'https://hangang.seoul.go.kr/www/contents/861.do?mid=854'),
    ('1059479', '여의도한강공원', 'FACILITY', '수상분수·안개분수', '^(?!.*요트마리나).*((수상|안개)\s*분수)', '2026-11-01', '2027-04-30', TRUE, 'https://hangang.seoul.go.kr/www/contents/862.do?mid=855'),
    ('1030763', '뚝섬한강공원', 'FACILITY', '음악분수', '분수', '2026-11-01', '2027-03-31', TRUE, 'https://hangang.seoul.go.kr/www/contents/775.do?mid=506'),
    ('1030763', '뚝섬한강공원', 'FACILITY', '벽천·조형물·오로라분수', '(벽천|조형물|오로라)\s*분수', '2026-11-01', '2027-04-30', TRUE, 'https://hangang.seoul.go.kr/www/contents/775.do?mid=506'),
    ('2756578', '뚝섬한강공원 벽천마당', 'FACILITY', '음악분수', '^(?!.*암벽 등반).*(분수|물줄기)', '2026-11-01', '2027-03-31', TRUE, 'https://hangang.seoul.go.kr/www/contents/775.do?mid=506'),
    ('2756578', '뚝섬한강공원 벽천마당', 'FACILITY', '벽천·조형물·오로라분수', '(벽천|조형물|오로라)\s*분수', '2026-11-01', '2027-04-30', TRUE, 'https://hangang.seoul.go.kr/www/contents/775.do?mid=506'),
    ('127859', '난지한강공원', 'FACILITY', '거울분수', '분수', '2026-11-01', '2027-04-30', TRUE, 'https://hangang.seoul.go.kr/www/contents/857.do?mid=523'),
    ('127859', '난지한강공원', 'FACILITY', '물놀이장분수', '물놀이', '2026-09-01', '2027-06-30', TRUE, 'https://hangang.seoul.go.kr/www/contents/858.do?mid=505'),
    ('970636', '이촌한강공원', 'FACILITY', '벽천분수', '벽천|분수', '2026-11-01', '2027-04-30', TRUE, 'https://hangang.seoul.go.kr/www/contents/775.do?mid=506'),
    ('128611', '서울숲', 'FACILITY', '나비정원', '나비', '2026-11-01', '2027-04-30', TRUE, 'https://parks.seoul.go.kr/mini/content.do?key=2605260009'),
    ('3442142', '서울숲 곤충식물원', 'FACILITY', '나비정원', '나비\s*정원', '2026-11-01', '2027-04-30', TRUE, 'https://parks.seoul.go.kr/mini/content.do?key=2605260009'),
    ('128611', '서울숲', 'FACILITY', '바닥분수', '분수', '2026-11-01', '2027-04-30', TRUE, 'https://parks.seoul.go.kr/mini/content.do?key=2605260009'),
    ('128611', '서울숲', 'FACILITY', '바닥분수', '분수', '2026-10-01', '2027-04-30', TRUE, 'https://seoulforest.or.kr/info/park-info'),
    ('1265735', '서서울호수공원', 'FACILITY', '소리분수', '^(?!.*몬드리안정원).*(분수)', '2026-11-01', '2027-04-30', TRUE, 'https://parks.seoul.go.kr/content.do?key=2604300017'),
    ('1265735', '서서울호수공원', 'FACILITY', '계류', '계류', '2026-10-01', '2027-04-30', TRUE, 'https://parks.seoul.go.kr/content.do?key=2604300017'),
    ('1265735', '서서울호수공원', 'FACILITY', '물놀이장', '물놀이', '2026-09-01', '2027-06-30', TRUE, 'https://parks.seoul.go.kr/content.do?key=2604300017'),
    ('127940', '보라매공원', 'FACILITY', '수경시설', '분수|수경', '2026-10-01', '2027-04-30', TRUE, 'https://parks.seoul.go.kr/park/detailView.do?key=2604070019&pIdx=25'),
    ('127940', '보라매공원', 'FACILITY', '테마 물놀이터', '물놀이', '2026-09-01', '2027-06-30', TRUE, 'https://parks.seoul.go.kr/park/detailView.do?key=2604070019&pIdx=25'),
    ('126825', '용마폭포공원', 'FACILITY', '인공폭포', '폭포(?!\s*(공원|외에도))', '2026-09-01', '2027-04-30', TRUE, 'https://www.jungnang.go.kr/portal/main/contents.do?menuNo=200371'),
    ('1115299', '봉화산근린공원', 'FACILITY', '인공폭포', '^(?!.*이벤트광장).*(폭포)', '2026-09-01', '2027-04-30', TRUE, 'https://www.jungnang.go.kr/portal/main/contents.do?menuNo=200602'),
    ('4093663', '별빛내린천', 'FACILITY', '어린이 물놀이장', '물놀이', '2026-09-01', '2027-06-30', TRUE, 'https://gwanakgongdan.or.kr/www/1615'),
    ('2650756', '망우역사문화공원', 'FACILITY', '셔틀버스', '셔틀', '2026-12-01', '2028-02-29', TRUE, 'https://www.manguripark.or.kr/bbs/content.php?co_id=MUP_106010&me_code=106010&lang=en'),
    ('1115203', '망우산(서울)', 'FACILITY', '셔틀버스', '셔틀', '2026-12-01', '2028-02-29', TRUE, 'https://www.manguripark.or.kr/bbs/content.php?co_id=MUP_106010&me_code=106010&lang=en'),
    ('2589349', '서울식물원', 'FACILITY', '마곡문화관', '마곡\s*문화관', '2027-01-01', '2027-03-15', FALSE, 'https://botanicpark.seoul.go.kr/front/board/newsView.do?sn=21301'),
    ('2733983', '서울식물원 호수공원', 'FACILITY', '물놀이터', '^(?!.*어린이놀이터).*(물놀이)', '2026-08-31', NULL, FALSE, 'https://culture.seoul.go.kr/culture/culture/cultureEvent/view.do?cultcode=158404&menuNo=200008'),
    ('2763675', '장안근린공원', 'FACILITY', '바닥분수', '^(?!.*황톳길).*(분수)', '2025-11-01', NULL, FALSE, 'https://www.ddm.go.kr/www/selectBbsNttView.do?key=400&bbsNo=38&nttNo=173583'),
    ('126532', '올림픽공원', 'FACILITY', '88마당·지구촌공원·전시마당', '88\s*(잔디)?\s*마당|지구촌\s*공원|전시\s*마당', '2026-11-01', '2027-05-31', TRUE, 'https://www.ksponco.or.kr/menu.es?mid=a20402000000'),
    ('1605036', '창경궁 대온실', 'FACILITY', '야간 내부 관람', '야간|밤', '2026-12-01', '2027-02-28', FALSE, 'https://royal.khs.go.kr/ROYAL/contents/R403000000.do?schM=view&schBcid=notice01&id=20261130132808983310'),
    ('126511', '창경궁', 'FACILITY', '대온실 야간 내부 관람', '(야간|밤).*온실|온실.*(야간|밤)', '2026-12-01', '2027-02-28', FALSE, 'https://royal.khs.go.kr/ROYAL/contents/R403000000.do?schM=view&schBcid=notice01&id=20261130132808983310'),
    ('126511', '창경궁', 'FACILITY', '궐내각사', '궐내\s*각사', '2025-09-22', NULL, FALSE, 'https://royal.khs.go.kr/ROYAL/contents/R403000000.do?schM=view&schBcid=notice01&id=20260227165959365512'),
    ('2733971', '노을공원(서울)', 'FACILITY', '파크골프장', '^(?!.*누에생태체험장).*(파크\s*골프)', '2026-12-01', '2027-03-31', TRUE, 'https://sports.seoul.go.kr/main/facilities/facilities_view.do?&ft_idx=922'),
    ('128021', '월드컵공원', 'FACILITY', '노을공원 파크골프장', '파크\s*골프', '2026-12-01', '2027-03-31', TRUE, 'https://sports.seoul.go.kr/main/facilities/facilities_view.do?&ft_idx=922'),
    ('126481', '도봉산', 'FACILITY', '개방 등산로 외 구역(봄)', NULL, '2027-03-01', '2027-05-15', TRUE, 'https://tour.dobong.go.kr/Contents.asp?code=10006269'),
    ('126481', '도봉산', 'FACILITY', '개방 등산로 외 구역(가을)', NULL, '2026-11-15', '2026-12-15', TRUE, 'https://tour.dobong.go.kr/Contents.asp?code=10006269'),
    ('126481', '도봉산', 'FACILITY', '통일교~서원교~금강암 우측 계곡', '서원교|금강암', NULL, '2028-12-31', FALSE, 'https://tour.dobong.go.kr/Contents.asp?code=10006269'),
    ('127220', '북한산국립공원(서울)', 'FACILITY', '보현봉 일원, 하루재~깔딱고개 일원', '보현봉|깔딱고개', '2027-01-01', '2031-12-31', FALSE, 'https://main.knps.or.kr/front/portal/open/pnewsDtl.do?menuNo=8000517&pnewsId=PNEWSM035677&searchParkId=121500&pnewsGrpCd=PNE01'),
    ('2783363', '북한산 백운대(우이동)', 'FACILITY', '보현봉 일원, 하루재~깔딱고개 일원', '보현봉|깔딱고개', '2027-01-01', '2031-12-31', FALSE, 'https://main.knps.or.kr/front/portal/open/pnewsDtl.do?menuNo=8000517&pnewsId=PNEWSM035677&searchParkId=121500&pnewsGrpCd=PNE01'),
    ('970460', '잠실한강공원', 'FACILITY', '4주차장', '4\s*주차장', '2025-03-01', '2030-05-31', FALSE, 'https://hangang.seoul.go.kr/www/contents/746.do?mid=622'),
    ('126500', '국립산림과학원(홍릉시험림)', 'FACILITY', '숲해설', '해설', '2026-12-01', '2027-03-31', FALSE, 'https://foresttrip.go.kr/pot/cc/nm/selectNticBbrssDtlView.do?hmpgId=ID05030006&menuId=005001&twbbsId=280515&bbrssMsterId=BBRSSMSTER_00000051'),
    ('126509', '덕수궁', 'FACILITY', '돈덕전', '돈덕전', '2026-10-13', '2026-11-01', FALSE, 'https://royal.khs.go.kr/ROYAL/contents/R403000000.do?schM=view&schBcid=notice01&id=20261012160106203424'),
    ('127642', '창덕궁과 후원 [유네스코 세계유산]', 'FACILITY', '궐내각사 일부', '궐내\s*각사', '2026-10-27', '2026-11-05', FALSE, 'https://royal.khs.go.kr/ROYAL/contents/R403000000.do?schM=view&schBcid=notice01&id=20261020173840343167'),
    ('2608977', '국립민속박물관', 'FACILITY', '상설전시관1', '상설\s*전시(관|실)?\s*(1|Ⅰ)', '2026-09-30', '2026-12-21', FALSE, 'https://www.nfm.go.kr/home/subIndex/1239.do');

-- 이름이 바뀌었으면 다른 장소일 수 있으므로 넣지 않고 멈춘다.
DO $$
DECLARE
    broken TEXT;
BEGIN
    SELECT string_agg(c.name, ', ') INTO broken
    FROM confirmed c LEFT JOIN places p ON p.tour_content_id = c.tour_content_id
    WHERE p.id IS NULL OR p.name <> c.name;
    IF broken IS NOT NULL THEN RAISE EXCEPTION '장소를 확인할 수 없음: %', broken; END IF;
END $$;

INSERT INTO place_closures (place_id, scope, facility, sentence_pattern, starts_on, ends_on, repeats_yearly, source_url, checked_on)
SELECT p.id, c.scope, c.facility, c.sentence_pattern, c.starts_on, c.ends_on, c.repeats_yearly, c.source_url, DATE '2026-12-26'
FROM confirmed c JOIN places p ON p.tour_content_id = c.tour_content_id
ON CONFLICT (place_id, facility, source_url) DO UPDATE SET
    scope = EXCLUDED.scope, sentence_pattern = EXCLUDED.sentence_pattern, starts_on = EXCLUDED.starts_on, ends_on = EXCLUDED.ends_on,
    repeats_yearly = EXCLUDED.repeats_yearly, checked_on = EXCLUDED.checked_on;
COMMIT;
