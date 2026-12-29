# 검색 DB: 벡터 검색(pgvector)과 반경 검색(PostGIS)을 한 DB에서 함께 쓴다.
FROM pgvector/pgvector:pg17
# PostGIS 패키지는 최신 17.x 서버 기준으로 빌드된다. 서버를 함께 올리지 않으면 확장을 불러오지 못한다.
RUN apt-get update && \
    apt-get install -y --no-install-recommends postgresql-17 postgresql-17-postgis-3 && \
    rm -rf /var/lib/apt/lists/*
