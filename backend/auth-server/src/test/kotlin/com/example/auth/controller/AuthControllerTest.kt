package com.example.auth.controller

import com.example.auth.config.SecurityConfig
import com.example.auth.dto.LoginResponse
import com.example.auth.dto.SignupResponse
import com.example.auth.exception.EmailAlreadyExistsException
import com.example.auth.exception.EmailNotVerifiedException
import com.example.auth.exception.InvalidCredentialsException
import com.example.auth.exception.InvalidOrExpiredCodeException
import com.example.auth.service.AuthService
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.mail.MailSendException
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post
import java.time.LocalDateTime

@WebMvcTest(AuthController::class)
@Import(SecurityConfig::class)
class AuthControllerTest {

    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockitoBean
    private lateinit var authService: AuthService

    private fun MockMvc.postJson(url: String, body: String) = post(url) {
        contentType = MediaType.APPLICATION_JSON
        content = body
    }

    @Nested
    inner class `POST 인증 코드 발송` {

        private val url = "/api/auth/signup/email"

        @Test
        fun `정상 요청이면 200과 안내 메시지를 반환한다`() {
            mockMvc.postJson(url, """{"email":"user@example.com"}""")
                .andExpect {
                    status { isOk() }
                    jsonPath("\$.email") { value("user@example.com") }
                    jsonPath("\$.message") { value("인증 코드를 이메일로 발송했습니다.") }
                }

            verify(authService).requestEmailVerification("user@example.com")
        }

        @Test
        fun `이메일 형식이 아니면 400 VALIDATION_ERROR`() {
            mockMvc.postJson(url, """{"email":"not-an-email"}""")
                .andExpect {
                    status { isBadRequest() }
                    jsonPath("\$.code") { value("VALIDATION_ERROR") }
                }
        }

        @Test
        fun `이메일이 비어 있으면 400 VALIDATION_ERROR`() {
            mockMvc.postJson(url, """{"email":""}""")
                .andExpect {
                    status { isBadRequest() }
                    jsonPath("\$.code") { value("VALIDATION_ERROR") }
                }
        }

        @Test
        fun `이미 가입된 이메일이면 409 EMAIL_ALREADY_EXISTS`() {
            doThrow(EmailAlreadyExistsException("user@example.com")).whenever(authService).requestEmailVerification(any())

            mockMvc.postJson(url, """{"email":"user@example.com"}""")
                .andExpect {
                    status { isConflict() }
                    jsonPath("\$.code") { value("EMAIL_ALREADY_EXISTS") }
                }
        }

        @Test
        fun `메일 발송에 실패하면 500 MAIL_SEND_FAILED`() {
            doThrow(MailSendException("smtp down")).whenever(authService).requestEmailVerification(any())

            mockMvc.postJson(url, """{"email":"user@example.com"}""")
                .andExpect {
                    status { isInternalServerError() }
                    jsonPath("\$.code") { value("MAIL_SEND_FAILED") }
                }
        }
    }

    @Nested
    inner class `POST 인증 코드 확인` {

        private val url = "/api/auth/signup/email/verify"

        @Test
        fun `코드가 맞으면 200과 verified true를 반환한다`() {
            mockMvc.postJson(url, """{"email":"user@example.com","code":"482913"}""")
                .andExpect {
                    status { isOk() }
                    jsonPath("\$.email") { value("user@example.com") }
                    jsonPath("\$.verified") { value(true) }
                }

            verify(authService).verifyEmail("user@example.com", "482913")
        }

        @Test
        fun `코드가 틀리거나 만료되었으면 400 INVALID_OR_EXPIRED_CODE`() {
            doThrow(InvalidOrExpiredCodeException()).whenever(authService).verifyEmail(any(), any())

            mockMvc.postJson(url, """{"email":"user@example.com","code":"000000"}""")
                .andExpect {
                    status { isBadRequest() }
                    jsonPath("\$.code") { value("INVALID_OR_EXPIRED_CODE") }
                }
        }

        @Test
        fun `코드가 비어 있으면 400 VALIDATION_ERROR`() {
            mockMvc.postJson(url, """{"email":"user@example.com","code":""}""")
                .andExpect {
                    status { isBadRequest() }
                    jsonPath("\$.code") { value("VALIDATION_ERROR") }
                }
        }
    }

    @Nested
    inner class `POST 회원가입` {

        private val url = "/api/auth/signup"

        @Test
        fun `정상 요청이면 201을 반환하고 응답에 비밀번호가 없다`() {
            whenever(authService.signup(any())).thenReturn(
                SignupResponse(1L, "user@example.com", LocalDateTime.of(2026, 9, 17, 10, 0))
            )

            mockMvc.postJson(url, """{"email":"user@example.com","password":"P@ssw0rd123"}""")
                .andExpect {
                    status { isCreated() }
                    jsonPath("\$.id") { value(1) }
                    jsonPath("\$.email") { value("user@example.com") }
                    jsonPath("\$.createdAt") { value("2026-09-17T10:00:00") }
                    jsonPath("\$.password") { doesNotExist() }
                }
        }

        @Test
        fun `이메일 인증을 하지 않았으면 400 EMAIL_NOT_VERIFIED`() {
            whenever(authService.signup(any())).thenThrow(EmailNotVerifiedException("user@example.com"))

            mockMvc.postJson(url, """{"email":"user@example.com","password":"P@ssw0rd123"}""")
                .andExpect {
                    status { isBadRequest() }
                    jsonPath("\$.code") { value("EMAIL_NOT_VERIFIED") }
                }
        }

        @Test
        fun `이미 가입된 이메일이면 409 EMAIL_ALREADY_EXISTS`() {
            whenever(authService.signup(any())).thenThrow(EmailAlreadyExistsException("user@example.com"))

            mockMvc.postJson(url, """{"email":"user@example.com","password":"P@ssw0rd123"}""")
                .andExpect {
                    status { isConflict() }
                    jsonPath("\$.code") { value("EMAIL_ALREADY_EXISTS") }
                }
        }

        @Test
        fun `비밀번호가 8자 미만이면 400 VALIDATION_ERROR`() {
            mockMvc.postJson(url, """{"email":"user@example.com","password":"1234567"}""")
                .andExpect {
                    status { isBadRequest() }
                    jsonPath("\$.code") { value("VALIDATION_ERROR") }
                }
        }

        @Test
        fun `비밀번호가 64자를 넘으면 400 VALIDATION_ERROR`() {
            val tooLong = "a".repeat(65)

            mockMvc.postJson(url, """{"email":"user@example.com","password":"$tooLong"}""")
                .andExpect {
                    status { isBadRequest() }
                    jsonPath("\$.code") { value("VALIDATION_ERROR") }
                }
        }

        @Test
        fun `이메일 형식이 아니면 400 VALIDATION_ERROR`() {
            mockMvc.postJson(url, """{"email":"not-an-email","password":"P@ssw0rd123"}""")
                .andExpect {
                    status { isBadRequest() }
                    jsonPath("\$.code") { value("VALIDATION_ERROR") }
                }
        }
    }

    @Nested
    inner class `POST 로그인` {

        private val url = "/api/auth/login"

        @Test
        fun `정상 요청이면 200과 토큰 정보를 반환한다`() {
            whenever(authService.login(any())).thenReturn(LoginResponse("signed.jwt.token", "Bearer", 3600L))

            mockMvc.postJson(url, """{"email":"user@example.com","password":"P@ssw0rd123"}""")
                .andExpect {
                    status { isOk() }
                    jsonPath("\$.accessToken") { value("signed.jwt.token") }
                    jsonPath("\$.tokenType") { value("Bearer") }
                    jsonPath("\$.expiresIn") { value(3600) }
                }
        }

        @Test
        fun `인증 없이도 호출할 수 있다`() {
            whenever(authService.login(any())).thenReturn(LoginResponse("signed.jwt.token", "Bearer", 3600L))

            mockMvc.postJson(url, """{"email":"user@example.com","password":"P@ssw0rd123"}""")
                .andExpect { status { isOk() } }
        }

        @Test
        fun `이메일 또는 비밀번호가 틀리면 401 INVALID_CREDENTIALS`() {
            whenever(authService.login(any())).thenThrow(InvalidCredentialsException())

            mockMvc.postJson(url, """{"email":"user@example.com","password":"wrong"}""")
                .andExpect {
                    status { isUnauthorized() }
                    jsonPath("\$.code") { value("INVALID_CREDENTIALS") }
                    jsonPath("\$.message") { value("이메일 또는 비밀번호가 올바르지 않습니다.") }
                }
        }

        @Test
        fun `이메일 형식이 아니면 400 VALIDATION_ERROR`() {
            mockMvc.postJson(url, """{"email":"not-an-email","password":"P@ssw0rd123"}""")
                .andExpect {
                    status { isBadRequest() }
                    jsonPath("\$.code") { value("VALIDATION_ERROR") }
                }
        }

        @Test
        fun `비밀번호가 비어 있으면 400 VALIDATION_ERROR`() {
            mockMvc.postJson(url, """{"email":"user@example.com","password":""}""")
                .andExpect {
                    status { isBadRequest() }
                    jsonPath("\$.code") { value("VALIDATION_ERROR") }
                }
        }

        @Test
        fun `로그인은 비밀번호 길이 규칙을 적용하지 않는다`() {
            whenever(authService.login(any())).thenThrow(InvalidCredentialsException())

            // 8자 미만이어도 검증 오류(400)가 아니라 인증 실패(401)로 응답해야 한다
            mockMvc.postJson(url, """{"email":"user@example.com","password":"1234"}""")
                .andExpect { status { isUnauthorized() } }
        }
    }
}
