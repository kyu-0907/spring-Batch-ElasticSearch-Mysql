package com.example.auth.integration

import com.example.auth.support.IntegrationTestSupport
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post

class SecurityIntegrationTest : IntegrationTestSupport() {

    @Test
    fun `회원가입과 로그인 엔드포인트는 인증 없이 접근할 수 있다`() {
        requestCode("user@example.com").andExpect { status { isOk() } }
        login("nobody@example.com", "P@ssw0rd123").andExpect { status { isUnauthorized() } } // 401은 인증 실패이지 접근 차단이 아님
    }

    @Test
    fun `CSRF 토큰 없이도 POST 요청이 처리된다`() {
        // CSRF가 켜져 있었다면 403이었을 요청이 애플리케이션 로직(400)까지 도달해야 한다
        postJson("/api/auth/login", """{"email":"not-an-email","password":"x"}""")
            .andExpect { status { isBadRequest() } }
    }

    @Test
    fun `Swagger 문서는 인증 없이 접근할 수 있다`() {
        mockMvc.get("/v3/api-docs").andExpect { status { isOk() } }
    }

    @Test
    fun `permitAll 대상이 아닌 경로는 인증 없이 접근할 수 없다`() {
        mockMvc.get("/api/protected").andExpect { status { isForbidden() } }
        mockMvc.post("/internal/anything").andExpect { status { isForbidden() } }
    }

    @Test
    fun `비밀번호 인코더는 BCrypt이다`() {
        assertThat(passwordEncoder).isInstanceOf(BCryptPasswordEncoder::class.java)
        assertThat(passwordEncoder.encode("x")).startsWith("\$2")
    }
}
