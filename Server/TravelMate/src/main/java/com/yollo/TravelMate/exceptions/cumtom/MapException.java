package com.yollo.TravelMate.exceptions.cumtom;

import com.yollo.TravelMate.exceptions.errorCodes.ErrorCode;

/**
 * 지도·길찾기 오류. ErrorCodeException을 상속해 공통 응답 형식과 ErrorCode를 그대로 쓰고,
 * 지도 오류에만 필요한 처리(외부 지도 API 장애 알림 등)는 MapExceptionHandler 한곳에 붙인다.
 */
public class MapException extends ErrorCodeException {

	public MapException(ErrorCode errorCode) {
		super(errorCode);
	}
}
