package com.yollo.TravelMate.domain.conversation.data;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 대화 한 턴을 스트리밍할 때 클라이언트로 보내는 SSE 이벤트 하나.
 * ConversationService가 진행 단계마다 만들고, ConversationController가 {@code event: 타입 / data: payload} 프레임으로 내보낸다.
 *
 * @param type    이벤트 종류. SSE의 event 이름이 된다.
 * @param payload 이벤트 내용. 종류마다 다르다(아래 Type 참고).
 */
public record ConversationStreamEvent(Type type, JsonNode payload) {
    /** 이벤트 종류. */
    public enum Type {
        STATUS,        // 진행 단계 알림. payload는 Phase 이름
        RESULT,        // 검증된 도구 결과(장소 목록 등). 설명이 끝나기 전에 화면에 먼저 그린다
        ANSWER_DELTA,  // 모델이 만들고 있는 답변 조각. payload는 문자열
        COMPLETE,      // 턴 완료. payload는 검증까지 마친 최종 ConversationResponse
        ERROR          // 처리 실패
    }

    /** STATUS 이벤트가 알리는 진행 단계. 사용자가 기다리는 동안 지금 무엇을 하는지 보여 준다. */
    public enum Phase {
        ACCEPTED,    // 요청 접수
        SELECTING,   // 모델이 도구를 고르는 중(첫 모델 호출)
        SEARCHING,   // 도구(장소 검색 등) 실행 중
        EXPLAINING   // 도구 결과를 받은 모델이 설명을 쓰는 중
    }
}
