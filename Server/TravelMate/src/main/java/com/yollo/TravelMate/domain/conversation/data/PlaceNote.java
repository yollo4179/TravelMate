package com.yollo.TravelMate.domain.conversation.data;

import java.util.List;

import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.Citation;

/** 추천한 장소 하나에 관한 사실 문장. LiLi의 대사와 섞지 않는다. */
public record PlaceNote(
        long placeId,
        List<Line> lines
) {
    public enum Kind {
        CONFIRMED,   // "조건이 딱 확인되지는 않은 곳"에서 확인한 조건의 이름표
        UNCERTAIN,   // 같은 구역에서 맞다는 문장은 있으나 근거 확인을 통과하지 못한 조건의 이름표와 그 문장
        REASON,      // 조건에 맞는다고 확인한 사실
        CAUTION,     // 근거가 엇갈리거나 방문에 큰 불편이 되는 사실
        UNVERIFIED   // 근거가 없어 확인하지 못한 조건
    }

    /** citations의 인용문은 서버가 원문에서 꺼낸 것이다. CONFIRMED와 UNVERIFIED는 인용이 없다. */
    public record Line(
            Kind kind,
            String text,
            List<Citation> citations
    ) {
        public Line {
            citations = List.copyOf(citations);
        }
    }

    public PlaceNote {
        lines = List.copyOf(lines);
    }
}
