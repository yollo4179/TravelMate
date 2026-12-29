-- 개선안 시제품(운영 스키마 아님): 원문 없이 벡터만 장소순으로 모은 좁은 표.
-- 장소의 상태·위치·분류는 넣지 않는다. 검색할 때 place_embeddings에서 바로 읽으므로 그 값은 어긋날 수 없다.
CREATE TABLE place_chunk_vectors (
    place_id BIGINT NOT NULL,
    slot SMALLINT NOT NULL,
    embedding HALFVEC(1024) NOT NULL,
    PRIMARY KEY (place_id, slot),
    -- 삭제: 활성 청크가 지워지면 같은 트랜잭션에서 함께 지워진다.
    FOREIGN KEY (place_id, slot) REFERENCES place_active_chunks (place_id, slot) ON DELETE CASCADE ON UPDATE CASCADE
);
ALTER TABLE place_chunk_vectors ALTER COLUMN embedding SET STORAGE PLAIN;

-- 추가: 활성 청크가 생기거나 다른 청크로 바뀌면 그 벡터를 옮겨 적는다.
CREATE FUNCTION copy_active_chunk_vector() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    DELETE FROM place_chunk_vectors WHERE place_id = NEW.place_id AND slot = NEW.slot;
    INSERT INTO place_chunk_vectors
    SELECT NEW.place_id, NEW.slot, c.embedding::halfvec(1024) FROM retrieval_chunk_contexts c
    WHERE c.chunk_id = NEW.chunk_id AND c.context_version = NEW.context_version AND NEW.role = 'subject' AND c.embedding IS NOT NULL;
    RETURN NULL;
END $$;
CREATE TRIGGER copy_active_chunk_vector AFTER INSERT OR UPDATE ON place_active_chunks
    FOR EACH ROW EXECUTE FUNCTION copy_active_chunk_vector();

-- 수정: 이미 활성인 청크의 벡터만 다시 계산된 경우. 활성 청크를 건드려 위 트리거를 다시 태운다.
CREATE FUNCTION refresh_active_chunk_vector() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    UPDATE place_active_chunks SET slot = slot WHERE chunk_id = NEW.chunk_id AND context_version = NEW.context_version;
    RETURN NULL;
END $$;
CREATE TRIGGER refresh_active_chunk_vector AFTER UPDATE OF embedding ON retrieval_chunk_contexts
    FOR EACH ROW EXECUTE FUNCTION refresh_active_chunk_vector();
CREATE INDEX IF NOT EXISTS idx_place_active_chunks_chunk ON place_active_chunks (chunk_id, context_version);

-- 어긋남 검사: 0행이어야 한다.
CREATE VIEW place_chunk_vector_mismatch AS
SELECT COALESCE(a.place_id, v.place_id) AS place_id, COALESCE(a.slot, v.slot) AS slot
FROM (SELECT a.place_id, a.slot, c.embedding::halfvec(1024) AS embedding FROM place_active_chunks a
      JOIN retrieval_chunk_contexts c USING (chunk_id, context_version) WHERE a.role = 'subject' AND c.embedding IS NOT NULL) a
FULL JOIN place_chunk_vectors v ON v.place_id = a.place_id AND v.slot = a.slot
WHERE a.embedding IS DISTINCT FROM v.embedding;
