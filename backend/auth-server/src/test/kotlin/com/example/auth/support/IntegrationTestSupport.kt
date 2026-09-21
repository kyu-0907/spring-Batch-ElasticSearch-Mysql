package com.example.auth.support

import com.example.auth.repository.AccountRepository
import com.example.auth.security.JwtTokenProvider
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.BeforeEach
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.verify
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.http.MediaType
import org.springframework.mail.SimpleMailMessage
import org.springframework.mail.javamail.JavaMailSender
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.post
import java.nio.charset.StandardCharsets

/**
 * 실제 MySQL/Redis 컨테이너 위에서 애플리케이션 전체를 띄우는 통합 테스트의 공통 기반.
 * 외부 SMTP 서버만 목(mock)으로 대체한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
abstract class IntegrationTestSupport {

    @Autowired
    protected lateinit var mockMvc: MockMvc

    @Autowired
    protected lateinit var accountRepository: AccountRepository

    @Autowired
    protected lateinit var redisTemplate: StringRedisTemplate

    @Autowired
    protected lateinit var passwordEncoder: PasswordEncoder

    @Autowired
    protected lateinit var jwtTokenProvider: JwtTokenProvider

    @Autowired
    protected lateinit var objectMapper: ObjectMapper

    @MockitoBean
    protected lateinit var mailSender: JavaMailSender

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun containerProperties(registry: DynamicPropertyRegistry) {
            TestContainers.registerMysql(registry)
            TestContainers.registerRedis(registry)
        }
    }

    @BeforeEach
    fun cleanUpStores() {
        accountRepository.deleteAllInBatch()
        redisTemplate.connectionFactory!!.connection.use { it.serverCommands().flushAll() }
    }

    protected fun codeKey(email: String) = "email-verification:$email"

    protected fun verifiedKey(email: String) = "email-verified:$email"

    protected fun signupBody(email: String, password: String) = """{"email":"$email","password":"$password"}"""

    protected fun loginBody(email: String, password: String) = """{"email":"$email","password":"$password"}"""

    protected fun postJson(url: String, body: String): ResultActionsDsl = mockMvc.post(url) {
        contentType = MediaType.APPLICATION_JSON
        content = body
    }

    protected fun requestCode(email: String): ResultActionsDsl =
        postJson("/api/auth/signup/email", """{"email":"$email"}""")

    protected fun verifyCode(email: String, code: String): ResultActionsDsl =
        postJson("/api/auth/signup/email/verify", """{"email":"$email","code":"$code"}""")

    protected fun signup(email: String, password: String): ResultActionsDsl =
        postJson("/api/auth/signup", signupBody(email, password))

    protected fun login(email: String, password: String): ResultActionsDsl =
        postJson("/api/auth/login", loginBody(email, password))

    /** Redis에 저장된 인증 코드를 읽는다 (메일 발송은 목이므로 저장값이 곧 사용자가 받는 코드). */
    protected fun storedCode(email: String): String = redisTemplate.opsForValue().get(codeKey(email))!!

    /** 인증 코드 요청 → 코드 확인까지 끝내 "인증 완료" 상태로 만든다. */
    protected fun completeEmailVerification(email: String) {
        requestCode(email).andExpect { status { isOk() } }
        verifyCode(email, storedCode(email)).andExpect { status { isOk() } }
    }

    /** 인증 → 가입까지 API로 수행하고 생성된 Account id를 반환한다. */
    protected fun registerAccount(email: String, password: String): Long {
        completeEmailVerification(email)
        val body = signup(email, password)
            .andExpect { status { isCreated() } }
            .andReturn().response.getContentAsString(StandardCharsets.UTF_8)
        return objectMapper.readTree(body)["id"].asLong()
    }

    protected fun bodyOf(result: ResultActionsDsl): JsonNode =
        objectMapper.readTree(result.andReturn().response.getContentAsString(StandardCharsets.UTF_8))

    /** 마지막으로 발송된 인증 메일을 가져온다. */
    protected fun sentMail(): SimpleMailMessage {
        val captor = argumentCaptor<SimpleMailMessage>()
        verify(mailSender).send(captor.capture())
        return captor.firstValue
    }
}
