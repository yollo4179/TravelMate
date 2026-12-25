package com.yollo.TravelMate.exceptions.errorCodes;

import com.fasterxml.jackson.annotation.JsonInclude;

import lombok.Builder;
import lombok.Getter;

@Getter
@JsonInclude(JsonInclude.Include.NON_NULL)
public class ErrorResponse {

	private final int status ; 
	private final String code; 
	private final String message ;
	/** 어느 값이 왜 틀렸는지. 검사 매핑이 있는 오류에만 담긴다. */
	private final String detail;
	
	
	@Builder
	public ErrorResponse(int status , String code, String message, String detail) {
		this.status = status ; 
		this.code = code; 
		this.message= message;
		this.detail = detail;
	}

	public static ErrorResponse of(ErrorType errorType) {
		return ErrorResponse.builder()
				.status(errorType.getHttpStatus().value())
				.code(errorType.getCode())
				.message(errorType.getMessage())
				.build();
	}
	
}
