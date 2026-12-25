package com.yollo.TravelMate.exceptions.cumtom;

import com.yollo.TravelMate.exceptions.errorCodes.ErrorType;

import lombok.Getter;

@Getter
public class ErrorCodeException extends RuntimeException{

	
	private final ErrorType errorCode ; 
	
	public ErrorCodeException(ErrorType errorCode) {
		super(errorCode.getMessage());
		this.errorCode = errorCode;
	}
}
