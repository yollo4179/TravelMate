package com.yollo.TravelMate.domain.conversation.service;

import java.util.List;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yollo.TravelMate.domain.conversation.service.RecommendationEvidence.Place;

import lombok.RequiredArgsConstructor;

/** 등급을 묻는 호출들이 함께 쓰는 입력의 조각. */
@Component
@RequiredArgsConstructor
class DecisionInputs {
    private final PlaceTypes types;
    private final ObjectMapper mapper;

    ObjectNode question(
            String message,
            AppliedConditions applied
    ) {
        var input = mapper.createObjectNode().put("message", message);
        if (!applied.labels().isEmpty()) input.set("appliedByServer", mapper.valueToTree(applied.labels()));
        return input;
    }

    void addTypeTable(
            ObjectNode input,
            List<String> spoken
    ) {
        var table = input.putObject("placeTypeTable");
        spoken.forEach(id -> table.putObject(id).set("words", mapper.valueToTree(types.words().get(id))));
    }

    void addPlaces(
            ObjectNode input,
            List<Place> places
    ) {
        var array = input.putArray("places");
        places.forEach(place -> array.add(RecommendationJudge.view(mapper, place)));
    }

    /** 읽을 문장이 있는 장소만, 검색 순위대로. */
    static List<Place> readable(RecommendationEvidence evidence) {
        return evidence.places().stream().filter(place -> !place.sentences().isEmpty()).toList();
    }
}
