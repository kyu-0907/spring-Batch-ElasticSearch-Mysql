package com.example.auth.integration

import com.example.auth.support.IntegrationTestSupport
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.regex.Pattern

class AuthFlowEndToEndIntegrationTest : IntegrationTestSupport() {

    @Test
    fun `이메일 인증 - 가입 - 로그인 - 토큰 검증까지 전체 흐름이 이어진다`() {
        val email = "newbie@example.com"
        val password = "P@ssw0rd123"

        // 1) 인증 코드 요청 → 사용자가 받은 메일에서 코드를 읽는다
        requestCode(email).andExpect { status { isOk() } }
        val mailedCode = Pattern.compile("\\d{6}").matcher(sentMail().text!!).let {
            check(it.find()) { "메일 본문에서 6자리 코드를 찾지 못했습니다" }
            it.group()
        }
        assertThat(mailedCode).isEqualTo(storedCode(email))

        // 2) 메일로 받은 코드로 인증
        verifyCode(email, mailedCode).andExpect { jsonPath("\$.verified") { value(true) } }

        // 3) 비밀번호를 제출해 가입 완료
        val signupBody = bodyOf(signup(email, password).andExpect { status { isCreated() } })
        val accountId = signupBody["id"].asLong()

        // 4) 가입한 계정으로 로그인
        val loginBody = bodyOf(login(email, password).andExpect { status { isOk() } })
        val token = loginBody["accessToken"].asText()

        // 5) 발급된 토큰의 주체가 방금 가입한 계정이다
        assertThat(jwtTokenProvider.validateToken(token)).isTrue()
        assertThat(jwtTokenProvider.getAccountIdFromToken(token)).isEqualTo(accountId)

        // 6) 이후에는 같은 이메일로 다시 가입을 시작할 수 없다
        requestCode(email).andExpect { status { isConflict() } }
    }

    @Test
    fun `가입하지 않은 사용자는 로그인할 수 없다`() {
        login("ghost@example.com", "P@ssw0rd123").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `인증만 하고 가입하지 않은 사용자는 로그인할 수 없다`() {
        completeEmailVerification("half@example.com")

        login("half@example.com", "P@ssw0rd123").andExpect { status { isUnauthorized() } }
    }
}
