package com.yollo.TravelMate.domain.conversation.service;

import java.io.IOException;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.domain.place.source.tourapi.classification.LclsSystemCodeLookup;

/** 장소 종류 표. 종류를 더하거나 고칠 때는 설정 파일만 바꾼다. 설명 글에 낱말이 나온 것은 종류를 확인한 것이 아니다. */
@Component
public class PlaceTypes {
    // "미타사(성동)"처럼 이름 뒤에 붙은 구분은 끝말이 아니다.
    private static final Pattern NAME_QUALIFIER = Pattern.compile("\\s*(\\([^)]*\\)|\\[[^\\]]*\\])\\s*$");

    public enum Presence {
        ITSELF,    // 장소 자체가 그 종류여야 한다
        INSIDE_OK  // 다른 장소 안에 있어도 된다
    }

    /**
     * @param words 사용자가 이 종류를 부르는 말
     * @param tourApiCodes TourAPI 분류 코드의 앞부분
     * @param nameEndings 장소 이름이 이 말로 끝나면 이 종류다
     * @param presence 다른 장소 안에 있어도 되는가. 적지 않은 표에서는 그 자체여야 한다
     * @param similar 이 종류가 없을 때 대신 볼 만한 종류
     * @param otherEndings 위의 말로 끝나도 이 말로 끝나면 다른 종류다. "길"은 거리지만 "숲길"은 산책길이다
     */
    public record Type(
            String id,
            String name,
            List<String> words,
            List<String> tourApiCodes,
            List<String> nameEndings,
            List<String> otherEndings,
            Presence presence,
            List<String> similar
    ) {
        public Type {
            presence = presence == null ? Presence.ITSELF : presence;
            similar = similar == null ? List.of() : similar;
            otherEndings = otherEndings == null ? List.of() : otherEndings;
        }
    }

    /** "전시"처럼 넓은 말. 묶음 안의 종류 중 하나면 맞는 것으로 본다. */
    record Group(
            String id,
            String name,
            List<String> words,
            List<String> types
    ) {}

    /**
     * 분류나 이름의 끝말이 실제와 다른 장소.
     *
     * @param name 장소 DB의 이름 그대로
     * @param types 실제 종류. 표에 맞는 종류가 없으면 비어 있다
     * @param reason 표를 고칠 사람이 볼 까닭
     */
    private record Correction(
            String name,
            List<String> types,
            String reason
    ) {}

    private record Table(
            List<Type> types,
            List<Group> groups,
            List<Correction> corrections
    ) {}

    private final Map<String, Type> types;
    private final Map<String, Group> groups;
    private final Map<String, List<String>> corrections;
    /** 장소 DB에는 분류 코드가 아니라 그 이름이 저장돼 있다. */
    private final Map<String, Set<String>> categoryNames;
    private final Map<String, List<String>> words = new LinkedHashMap<>();

    public PlaceTypes(
            LclsSystemCodeLookup codes,
            ObjectMapper mapper,
            @Value("${travelmate.conversation.decision:STAGED}") DecisionMethod method
    ) {
        Table table = read(mapper, method.placeTypes());
        types = table.types().stream().collect(Collectors.toMap(Type::id, Function.identity()));
        groups = table.groups().stream().collect(Collectors.toMap(Group::id, Function.identity()));
        corrections = table.corrections().stream().collect(Collectors.toMap(Correction::name, Correction::types));
        categoryNames = table.types().stream().collect(Collectors.toMap(Type::id, type -> type.tourApiCodes().stream()
                .flatMap(code -> codes.namesUnder(code).stream()).collect(Collectors.toUnmodifiableSet())));
        table.types().forEach(type -> words.put(type.id(), type.words()));
        table.groups().forEach(group -> words.put(group.id(), group.words()));
        var used = Stream.of(
                table.groups().stream().map(Group::types),
                table.corrections().stream().map(Correction::types),
                table.types().stream().map(Type::similar)
        ).flatMap(Function.identity()).flatMap(List::stream).toList();
        if (!types.keySet().containsAll(used)) {
            throw new IllegalStateException("묶음, 비슷한 종류, 바로잡은 장소에 표에 없는 장소 종류가 있습니다: " + method.placeTypes());
        }
    }

    private static Table read(
            ObjectMapper mapper,
            String resource
    ) {
        try (var json = new ClassPathResource(resource).getInputStream()) {
            return mapper.readValue(json, Table.class);
        } catch (IOException exception) {
            throw new IllegalStateException("장소 종류 표를 읽지 못했습니다: " + resource, exception);
        }
    }

    /** 표에 있는 종류와 묶음마다 사용자가 쓰는 말. */
    Map<String, List<String>> words() {
        return words;
    }

    /** LLM이 분위기나 활동에서 짐작한 종류를 거르려고, 그 종류를 부르는 말이 실제로 나온 것만 남긴다. */
    List<String> spoken(
            Collection<String> ids,
            String message
    ) {
        return ids.stream().distinct().filter(id -> words.get(id).stream().anyMatch(message::contains)).toList();
    }

    /** 말한 종류 가운데 분류나 이름으로 확인된 첫 번째. */
    Optional<Type> confirmed(
            Collection<String> ids,
            String placeName,
            String sourceCategory
    ) {
        return each(ids)
                .filter(type -> matches(type, placeName, sourceCategory))
                .findFirst();
    }

    /** 말한 종류 가운데 다른 장소 안에 있어도 되는 것. */
    List<Type> insideOk(Collection<String> ids) {
        return each(ids).filter(type -> type.presence() == Presence.INSIDE_OK).toList();
    }

    /** 말한 종류와 비슷한 종류. 말한 종류나 빼 달라고 한 종류는 넣지 않는다. */
    List<String> similar(
            Collection<String> asked,
            Collection<String> excluded
    ) {
        Set<String> left = Stream.concat(each(asked), each(excluded)).map(Type::id).collect(Collectors.toSet());
        return each(asked).flatMap(type -> type.similar().stream()).distinct().filter(id -> !left.contains(id)).toList();
    }

    /** 넓은 말은 그 안의 종류로 풀어 쓴다. */
    Stream<Type> each(Collection<String> ids) {
        return ids.stream()
                .flatMap(id -> groups.containsKey(id) ? groups.get(id).types().stream() : Stream.of(id))
                .distinct()
                .map(types::get);
    }

    private boolean matches(
            Type type,
            String placeName,
            String sourceCategory
    ) {
        if (corrections.containsKey(placeName)) return corrections.get(placeName).contains(type.id());
        if (sourceCategory != null && categoryNames.get(type.id()).contains(sourceCategory)) return true;
        String name = NAME_QUALIFIER.matcher(placeName).replaceAll("");
        return type.nameEndings().stream().anyMatch(name::endsWith) && type.otherEndings().stream().noneMatch(name::endsWith);
    }
}
