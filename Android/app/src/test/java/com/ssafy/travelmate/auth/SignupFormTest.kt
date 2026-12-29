package com.ssafy.travelmate.auth

import com.ssafy.travelmate.repositories.DuplicateCheck
import com.ssafy.travelmate.viewmodels.login.SignupForm
import com.ssafy.travelmate.viewmodels.login.SignupStatus
import org.junit.Assert.*
import org.junit.Test

class SignupFormTest {
    private val valid = SignupForm(
        userId = "traveler",
        password = "abc1234!",
        email = " traveler@example.org ",
        nickname = "여행자",
        agreed = true,
        userIdCheck = DuplicateCheck.AVAILABLE,
        nicknameCheck = DuplicateCheck.AVAILABLE
    )

    @Test
    fun submitRequiresBothChecksAndAgreement() {
        assertTrue(valid.canSubmit)
        assertFalse(valid.copy(status = SignupStatus.SUBMITTING).canSubmit)
        val missingAgreement = valid.copy(agreed = false)
        assertTrue(missingAgreement.showAgreementWarning)
        assertFalse(missingAgreement.canSubmit)
        assertFalse(missingAgreement.copy(nicknameCheck = null).showAgreementWarning)
        assertEquals("아이디를 입력해주세요.", SignupForm().advice)
        assertEquals("아이디 중복 확인이 필요합니다.", valid.copy(userIdCheck = null).advice)
        assertEquals("닉네임 중복 확인이 필요합니다.", valid.copy(nicknameCheck = null).advice)
        assertFalse(valid.copy(userId = " ").canSubmit)
        assertFalse(valid.copy(nickname = " ").canSubmit)
    }

    @Test
    fun passwordAndEmailMatchWebRules() {
        listOf("abc123!", "abcdefgh!", "1234567!", "abc12345", "abc1234_", "abc1234! ").forEach {
            assertFalse(valid.copy(password = it).canSubmit)
        }
        listOf("a@b.c", "a@b", "a b@example.org", "a@b.12").forEach {
            assertFalse(valid.copy(email = it).canSubmit)
        }
        assertEquals("올바른 이메일 형식이 아닙니다.", valid.copy(email = "invalid").advice)
    }
}
