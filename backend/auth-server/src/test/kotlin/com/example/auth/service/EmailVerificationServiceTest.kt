package com.example.auth.service

import com.example.auth.exception.InvalidOrExpiredCodeException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.mail.SimpleMailMessage
import org.springframework.mail.javamail.JavaMailSender
import java.time.Duration

class EmailVerificationServiceTest {

    private val email = "user@example.com"
    private val codeKey = "email-verification:$email"
    private val verifiedKey = "email-verified:$email"

    private val redisTemplate: StringRedisTemplate = mock()
    private val valueOps: ValueOperations<String, String> = mock()
    private val mailSender: JavaMailSender = mock()

    private lateinit var service: EmailVerificationService

    @BeforeEach
    fun setUp() {
        whenever(redisTemplate.opsForValue()).thenReturn(valueOps)
        service = EmailVerificationService(redisTemplate, mailSender, 300, 1800)
    }

    @Test
    fun `인증 코드는 6자리 숫자로 Redis에 TTL과 함께 저장된다`() {
        service.sendVerificationCode(email)

        val codeCaptor = argumentCaptor<String>()
        verify(valueOps).set(eq(codeKey), codeCaptor.capture(), eq(Duration.ofSeconds(300)))
        assertThat(codeCaptor.firstValue).matches("\\d{6}")
    }

    @Test
    fun `저장한 코드와 같은 코드가 담긴 메일이 해당 이메일로 발송된다`() {
        service.sendVerificationCode(email)

        val codeCaptor = argumentCaptor<String>()
        verify(valueOps).set(eq(codeKey), codeCaptor.capture(), any<Duration>())
        val mailCaptor = argumentCaptor<SimpleMailMessage>()
        verify(mailSender).send(mailCaptor.capture())

        val mail = mailCaptor.firstValue
        assertThat(mail.to).containsExactly(email)
        assertThat(mail.text).contains(codeCaptor.firstValue)
    }

    @Test
    fun `코드가 일치하면 인증 코드를 지우고 인증 완료 상태를 TTL과 함께 저장한다`() {
        whenever(valueOps.get(codeKey)).thenReturn("123456")

        service.verifyCode(email, "123456")

        verify(redisTemplate).delete(codeKey)
        verify(valueOps).set(eq(verifiedKey), eq("true"), eq(Duration.ofSeconds(1800)))
    }

    @Test
    fun `코드가 만료되어 Redis에 없으면 예외가 발생한다`() {
        whenever(valueOps.get(codeKey)).thenReturn(null)

        assertThrows<InvalidOrExpiredCodeException> { service.verifyCode(email, "123456") }
    }

    @Test
    fun `코드가 다르면 예외가 발생하고 인증 완료 상태는 저장되지 않는다`() {
        whenever(valueOps.get(codeKey)).thenReturn("123456")

        assertThrows<InvalidOrExpiredCodeException> { service.verifyCode(email, "000000") }

        verify(valueOps, never()).set(eq(verifiedKey), any(), any<Duration>())
        verify(redisTemplate, never()).delete(codeKey)
    }

    @Test
    fun `인증 완료 키가 있으면 isVerified는 true이다`() {
        whenever(redisTemplate.hasKey(verifiedKey)).thenReturn(true)

        assertThat(service.isVerified(email)).isTrue()
    }

    @Test
    fun `인증 완료 키가 없으면 isVerified는 false이다`() {
        whenever(redisTemplate.hasKey(verifiedKey)).thenReturn(false)

        assertThat(service.isVerified(email)).isFalse()
    }

    @Test
    fun `clearVerified는 인증 완료 키를 삭제한다`() {
        service.clearVerified(email)

        verify(redisTemplate).delete(verifiedKey)
    }
}
