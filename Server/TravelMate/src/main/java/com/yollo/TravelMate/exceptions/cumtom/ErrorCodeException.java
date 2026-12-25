package com.yollo.TravelMate.exceptions.cumtom;

import com.yollo.TravelMate.exceptions.errorCodes.ErrorType;

import lombok.Getter;

/**
 * 서비스 코드가 "이 오류 코드로 실패했다"고 알릴 때 던지는 예외.
 * 오류 코드(ErrorType) 하나만 담고, 응답으로 바꾸는 일은 GlobalExceptionHandler가 한다.
 * 예: {@code throw new ErrorCodeException(RoomErrorCode.NOT_FOUND)}
 */
@Getter
public class ErrorCodeException extends RuntimeException{

	/** 실패 원인 오류 코드. 응답의 status·code·message와 코드별 핸들러 조회에 쓰인다. */
	private final ErrorType errorCode ; 
	
	/** 예외 메시지를 오류 코드의 문구로 채운다. 로그와 스택 트레이스에서 원인을 바로 읽게 하기 위해서다. */
	public ErrorCodeException(ErrorType errorCode) {
		super(errorCode.getMessage());
		this.errorCode = errorCode;
	}
}
