package com.example.auth.service

import com.example.auth.domain.Account
import com.example.auth.dto.LoginRequest
import com.example.auth.dto.SignupRequest
import com.example.auth.exception.EmailAlreadyExistsException
import com.example.auth.exception.EmailNotVerifiedException
import com.example.auth.exception.InvalidCredentialsException
import com.example.auth.exception.InvalidOrExpiredCodeException
import com.example.auth.repository.AccountRepository
import com.example.auth.security.JwtTokenProvider
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import org.springframework.test.util.ReflectionTestUtils

class AuthServiceTest {

    private val email = "user@example.com"
    private val rawPassword = "P@ssw0rd123"

    private val accountRepository: AccountRepository = mock()
    private val emailVerificationService: EmailVerificationService = mock()
    private val jwtTokenProvider: JwtTokenProvider = mock()
    private val passwordEncoder = spy(BCryptPasswordEncoder(4))

    private lateinit var authService: AuthService

    @BeforeEach
    fun setUp() {
        authService = AuthService(accountRepository, passwordEncoder, emailVerificationService, jwtTokenProvider)
    }

    private fun accountWithId(id: Long, email: String = this.email, password: String = passwordEncoder.encode(rawPassword)) =
        Account(email, password).also { ReflectionTestUtils.setField(it, "id", id) }

    @Nested
    inner class 이메일_인증_코드_발송 {

        @Test
        fun `가입되지 않은 이메일이면 인증 코드를 발송한다`() {
            whenever(accountRepository.existsByEmail(email)).thenReturn(false)

            authService.requestEmailVerification(email)

            verify(emailVerificationService).sendVerificationCode(email)
        }

        @Test
        fun `이미 가입된 이메일이면 예외가 발생하고 코드는 발송되지 않는다`() {
            whenever(accountRepository.existsByEmail(email)).thenReturn(true)

            assertThrows<EmailAlreadyExistsException> { authService.requestEmailVerification(email) }

            verifyNoInteractions(emailVerificationService)
        }
    }

    @Nested
    inner class 이메일_인증_코드_확인 {

        @Test
        fun `코드 검증을 EmailVerificationService에 위임한다`() {
            authService.verifyEmail(email, "123456")

            verify(emailVerificationService).verifyCode(email, "123456")
        }

        @Test
        fun `코드 검증 실패 예외는 그대로 전달된다`() {
            whenever(emailVerificationService.verifyCode(email, "000000")).thenThrow(InvalidOrExpiredCodeException())

            assertThrows<InvalidOrExpiredCodeException> { authService.verifyEmail(email, "000000") }
        }
    }

    @Nested
    inner class 회원가입 {

        private val request = SignupRequest(email, rawPassword)

        @Test
        fun `인증을 완료한 이메일이면 계정을 저장하고 응답에 비밀번호를 포함하지 않는다`() {
            whenever(emailVerificationService.isVerified(email)).thenReturn(true)
            whenever(accountRepository.existsByEmail(email)).thenReturn(false)
            whenever(accountRepository.save(any<Account>())).thenAnswer {
                it.getArgument<Account>(0).also { saved -> ReflectionTestUtils.setField(saved, "id", 1L) }
            }

            val response = authService.signup(request)

            assertThat(response.id).isEqualTo(1L)
            assertThat(response.email).isEqualTo(email)
            assertThat(response.createdAt).isNotNull()
        }

        @Test
        fun `비밀번호는 평문이 아니라 BCrypt 해시로 저장된다`() {
            whenever(emailVerificationService.isVerified(email)).thenReturn(true)
            whenever(accountRepository.existsByEmail(email)).thenReturn(false)
            whenever(accountRepository.save(any<Account>())).thenAnswer {
                it.getArgument<Account>(0).also { saved -> ReflectionTestUtils.setField(saved, "id", 1L) }
            }

            authService.signup(request)

            val captor = argumentCaptor<Account>()
            verify(accountRepository).save(captor.capture())
            val saved = captor.firstValue
            assertThat(saved.email).isEqualTo(email)
            assertThat(saved.password).isNotEqualTo(rawPassword)
            assertThat(saved.password).startsWith("\$2")
            assertThat(passwordEncoder.matches(rawPassword, saved.password)).isTrue()
        }

        @Test
        fun `가입이 끝나면 인증 완료 상태를 삭제한다`() {
            whenever(emailVerificationService.isVerified(email)).thenReturn(true)
            whenever(accountRepository.existsByEmail(email)).thenReturn(false)
            whenever(accountRepository.save(any<Account>())).thenAnswer {
                it.getArgument<Account>(0).also { saved -> ReflectionTestUtils.setField(saved, "id", 1L) }
            }

            authService.signup(request)

            verify(emailVerificationService).clearVerified(email)
        }

        @Test
        fun `이메일 인증을 하지 않았으면 예외가 발생하고 DB는 조회조차 하지 않는다`() {
            whenever(emailVerificationService.isVerified(email)).thenReturn(false)

            assertThrows<EmailNotVerifiedException> { authService.signup(request) }

            verifyNoInteractions(accountRepository)
            verify(emailVerificationService, never()).clearVerified(any())
        }

        @Test
        fun `동시 가입으로 DB unique 제약에 걸리면 중복 이메일 예외로 변환되고 인증 상태는 유지된다`() {
            whenever(emailVerificationService.isVerified(email)).thenReturn(true)
            whenever(accountRepository.existsByEmail(email)).thenReturn(false)
            whenever(accountRepository.save(any<Account>())).thenThrow(DataIntegrityViolationException("duplicate"))

            assertThrows<EmailAlreadyExistsException> { authService.signup(request) }

            verify(emailVerificationService, never()).clearVerified(any())
        }

        @Test
        fun `인증 후 그 사이 같은 이메일이 가입되었으면 예외가 발생하고 저장되지 않는다`() {
            whenever(emailVerificationService.isVerified(email)).thenReturn(true)
            whenever(accountRepository.existsByEmail(email)).thenReturn(true)

            assertThrows<EmailAlreadyExistsException> { authService.signup(request) }

            verify(accountRepository, never()).save(any<Account>())
            verify(emailVerificationService, never()).clearVerified(any())
        }
    }

    @Nested
    inner class 로그인 {

        private val request = LoginRequest(email, rawPassword)

        @Test
        fun `이메일과 비밀번호가 맞으면 Account id로 발급한 토큰을 반환한다`() {
            val account = accountWithId(7L)
            whenever(accountRepository.findByEmail(email)).thenReturn(account)
            whenever(jwtTokenProvider.generateToken(7L)).thenReturn("signed.jwt.token")
            whenever(jwtTokenProvider.expiresInSeconds).thenReturn(3600L)

            val response = authService.login(request)

            assertThat(response.accessToken).isEqualTo("signed.jwt.token")
            assertThat(response.tokenType).isEqualTo("Bearer")
            assertThat(response.expiresIn).isEqualTo(3600L)
        }

        @Test
        fun `비밀번호가 틀리면 예외가 발생하고 토큰은 발급되지 않는다`() {
            val account = accountWithId(7L)
            whenever(accountRepository.findByEmail(email)).thenReturn(account)

            assertThrows<InvalidCredentialsException> {
                authService.login(LoginRequest(email, "wrong-password"))
            }

            verifyNoInteractions(jwtTokenProvider)
        }

        @Test
        fun `가입되지 않은 이메일이면 예외가 발생하고 토큰은 발급되지 않는다`() {
            whenever(accountRepository.findByEmail(email)).thenReturn(null)

            assertThrows<InvalidCredentialsException> { authService.login(request) }

            verifyNoInteractions(jwtTokenProvider)
        }

        @Test
        fun `없는 이메일과 틀린 비밀번호는 같은 메시지로 응답한다`() {
            val account = accountWithId(7L)
            whenever(accountRepository.findByEmail(email)).thenReturn(account)
            whenever(accountRepository.findByEmail("nobody@example.com")).thenReturn(null)

            val wrongPassword = assertThrows<InvalidCredentialsException> {
                authService.login(LoginRequest(email, "wrong-password"))
            }
            val unknownEmail = assertThrows<InvalidCredentialsException> {
                authService.login(LoginRequest("nobody@example.com", rawPassword))
            }

            assertThat(unknownEmail.message).isEqualTo(wrongPassword.message)
        }

        @Test
        fun `가입되지 않은 이메일이어도 비밀번호 비교를 한 번 수행해 처리 시간 차이를 줄인다`() {
            whenever(accountRepository.findByEmail("nobody@example.com")).thenReturn(null)

            assertThrows<InvalidCredentialsException> {
                authService.login(LoginRequest("nobody@example.com", rawPassword))
            }

            verify(passwordEncoder, times(1)).matches(eq(rawPassword), any<String>())
        }
    }
}
