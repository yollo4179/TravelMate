package com.yollo.TravelMate.exceptions.errorCodes;

import org.springframework.http.HttpStatus;

/**
 * 오류 코드의 공통 모양. enum은 파일을 나눌 수 없으므로 분야별 enum(RouteErrorCode 등)이
 * 이 인터페이스를 구현해 파일 단위로 나뉜다. 예외·응답·핸들러는 이 타입만 안다.
 *
 * <p>규칙
 * <ul>
 *   <li>새 오류 코드는 그 분야의 {@code XxxErrorCode}(domain/xxx/exception)에 넣는다. 분야 enum이 없으면 새로 만든다.</li>
 *   <li>응답 code 값(ERR_*)은 클라이언트와의 약속이라 바꾸지 않는다. 상수 이름과 문구는 바꿔도 된다.</li>
 *   <li>특별 처리가 필요한 코드는 enum이 아니라 ErrorCodeHandler 구현(@Component)으로 붙인다.</li>
 * </ul>
 */
public interface ErrorType {

    /** 응답할 HTTP 상태. */
    HttpStatus getHttpStatus();

    /** 응답 code(ERR_*). 분야 사이에 겹치면 안 된다(ErrorCodeCatalogTest가 검사). */
    String getCode();

    /** 사용자에게 보일 기본 문구. */
    String getMessage();
}
