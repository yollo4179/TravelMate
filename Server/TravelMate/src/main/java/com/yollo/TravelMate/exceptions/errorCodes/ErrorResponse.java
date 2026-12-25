package com.yollo.TravelMate.exceptions.errorCodes;

import com.fasterxml.jackson.annotation.JsonInclude;

import lombok.Builder;
import lombok.Getter;

/**
 * 클라이언트가 받는 오류 응답 본문: {@code {"status", "code", "message", "detail"?}}.
 * 클라이언트는 code로 분기하고, detail은 어느 값이 왜 틀렸는지 알려 줄 때만 담는다(null이면 응답에서 빠짐).
 */
@Getter
@JsonInclude(JsonInclude.Include.NON_NULL)
public class ErrorResponse {

	/** HTTP 상태 번호(400, 401 등). 응답 헤더의 상태와 같은 값이다. */
	private final int status ; 
	/** 오류 code(ERR_*). 클라이언트가 분기에 쓰는 약속이라 바꾸지 않는다. */
	private final String code; 
	/** 사용자에게 보일 문구. */
	private final String message ;
	/** 어느 값이 왜 틀렸는지. 검사 매핑이 있는 오류에만 담긴다. */
	private final String detail;
	
	/** 모든 칸을 직접 정해 응답을 만든다. 문구를 예외 메시지로 바꾸거나 detail을 담을 때 쓴다. */
	@Builder
	public ErrorResponse(int status , String code, String message, String detail) {
		this.status = status ; 
		this.code = code; 
		this.message= message;
		this.detail = detail;
	}

	/** 오류 코드에 정해진 status·code·message로 응답을 만든다. 기본 처리와 코드별 핸들러가 같은 모양으로 응답하게 한다. */
	public static ErrorResponse of(ErrorType errorType) {
		return ErrorResponse.builder()
				.status(errorType.getHttpStatus().value())
				.code(errorType.getCode())
				.message(errorType.getMessage())
				.build();
	}
	
}
