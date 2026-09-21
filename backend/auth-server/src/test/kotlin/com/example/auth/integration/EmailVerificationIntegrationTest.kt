package com.example.auth.integration

import com.example.auth.domain.Account
import com.example.auth.support.IntegrationTestSupport
import org.assertj.core.api.Assertions.assertThat
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.springframework.mail.MailSendException
import org.springframework.mail.SimpleMailMessage
import java.time.Duration

class EmailVerificationIntegrationTest : IntegrationTestSupport() {

    private val email = "user@example.com"

    @Test
    fun `인증 코드를 요청하면 6자리 코드가 5분 이내 TTL로 Redis에 저장된다`() {
        requestCode(email).andExpect {
            status { isOk() }
            jsonPath("\$.email") { value(email) }
            jsonPath("\$.message") { value("인증 코드를 이메일로 발송했습니다.") }
        }

        assertThat(storedCode(email)).matches("\\d{6}")
        val ttl = redisTemplate.getExpire(codeKey(email))
        assertThat(ttl).isBetween(1L, 300L)
    }

    @Test
    fun `발송된 메일은 요청한 이메일로 가고 본문에 저장된 코드가 들어 있다`() {
        requestCode(email).andExpect { status { isOk() } }

        val mail = sentMail()
        assertThat(mail.to).containsExactly(email)
        assertThat(mail.subject).contains("인증 코드")
        assertThat(mail.text).contains(storedCode(email))
    }

    @Test
    fun `이미 가입된 이메일이면 409이고 코드 저장도 메일 발송도 하지 않는다`() {
        accountRepository.saveAndFlush(Account(email, "hashed"))

        requestCode(email).andExpect {
            status { isConflict() }
            jsonPath("\$.code") { value("EMAIL_ALREADY_EXISTS") }
        }

        assertThat(redisTemplate.hasKey(codeKey(email))).isFalse()
        verifyNoInteractions(mailSender)
    }

    @Test
    fun `이메일 형식이 잘못되면 400이고 아무것도 저장하지 않는다`() {
        requestCode("not-an-email").andExpect {
            status { isBadRequest() }
            jsonPath("\$.code") { value("VALIDATION_ERROR") }
        }

        assertThat(redisTemplate.keys("*")).isEmpty()
        verifyNoInteractions(mailSender)
    }

    @Test
    fun `코드를 다시 요청하면 TTL이 갱신되고 메일이 다시 발송된다`() {
        requestCode(email).andExpect { status { isOk() } }
        redisTemplate.expire(codeKey(email), Duration.ofSeconds(10))
        assertThat(redisTemplate.getExpire(codeKey(email))).isLessThanOrEqualTo(10L)

        requestCode(email).andExpect { status { isOk() } }

        assertThat(redisTemplate.getExpire(codeKey(email))).isGreaterThan(10L)
        verify(mailSender, times(2)).send(any<SimpleMailMessage>())
    }

    @Test
    fun `인증 코드를 여러 번 요청하면 이전 코드는 Redis에서 사라지고 최신 코드만 남는다`() {
        requestCode(email).andExpect { status { isOk() } }
        val oldCode = storedCode(email)

        requestCode(email).andExpect { status { isOk() } }
        val latestCode = storedCode(email)
        // 새 코드가 우연히 이전 코드와 같아지는 경우(1/900000)를 피하기 위해 한 번 더 요청한다
        if (latestCode == oldCode) requestCode(email).andExpect { status { isOk() } }

        assertThat(storedCode(email)).isNotEqualTo(oldCode)
        assertThat(redisTemplate.keys("email-verification:*")).containsExactly(codeKey(email))
    }

    @Test
    fun `인증 코드를 여러 번 요청하면 이전 코드로는 인증할 수 없고 최신 코드로만 인증된다`() {
        requestCode(email).andExpect { status { isOk() } }
        val oldCode = storedCode(email)
        // 새 코드가 우연히 이전 코드와 같아지는 경우를 피하기 위해 이전 코드를 고정값으로 바꿔 둔다
        val staleCode = if (oldCode == "000000") "111111" else "000000"
        redisTemplate.opsForValue().set(codeKey(email), staleCode)

        requestCode(email).andExpect { status { isOk() } }
        val latestCode = storedCode(email)
        assertThat(latestCode).isNotEqualTo(staleCode)

        verifyCode(email, staleCode).andExpect {
            status { isBadRequest() }
            jsonPath("\$.code") { value("INVALID_OR_EXPIRED_CODE") }
        }
        assertThat(redisTemplate.hasKey(verifiedKey(email))).isFalse()
        assertThat(storedCode(email)).isEqualTo(latestCode)

        verifyCode(email, latestCode).andExpect {
            status { isOk() }
            jsonPath("\$.verified") { value(true) }
        }
        assertThat(redisTemplate.opsForValue().get(verifiedKey(email))).isEqualTo("true")
    }

    @Test
    fun `메일 발송에 실패하면 500 MAIL_SEND_FAILED`() {
        doThrow(MailSendException("smtp down")).whenever(mailSender).send(any<SimpleMailMessage>())

        requestCode(email).andExpect {
            status { isInternalServerError() }
            jsonPath("\$.code") { value("MAIL_SEND_FAILED") }
        }
    }

    @Test
    fun `올바른 코드를 보내면 인증 완료 상태가 저장되고 인증 코드는 삭제된다`() {
        requestCode(email)
        val code = storedCode(email)

        verifyCode(email, code).andExpect {
            status { isOk() }
            jsonPath("\$.email") { value(email) }
            jsonPath("\$.verified") { value(true) }
        }

        assertThat(redisTemplate.hasKey(codeKey(email))).isFalse()
        assertThat(redisTemplate.opsForValue().get(verifiedKey(email))).isEqualTo("true")
        assertThat(redisTemplate.getExpire(verifiedKey(email))).isBetween(1L, 1800L)
    }

    @Test
    fun `틀린 코드를 보내면 400이고 인증 완료 상태는 생기지 않으며 기존 코드는 유지된다`() {
        requestCode(email)
        val code = storedCode(email)
        val wrong = if (code == "000000") "111111" else "000000"

        verifyCode(email, wrong).andExpect {
            status { isBadRequest() }
            jsonPath("\$.code") { value("INVALID_OR_EXPIRED_CODE") }
        }

        assertThat(redisTemplate.hasKey(verifiedKey(email))).isFalse()
        assertThat(storedCode(email)).isEqualTo(code)
    }

    @Test
    fun `코드를 요청한 적이 없으면 400`() {
        verifyCode(email, "123456").andExpect {
            status { isBadRequest() }
            jsonPath("\$.code") { value("INVALID_OR_EXPIRED_CODE") }
        }
    }

    @Test
    fun `코드가 실제로 만료되면 맞는 코드여도 400`() {
        requestCode(email)
        val code = storedCode(email)
        redisTemplate.expire(codeKey(email), Duration.ofSeconds(1))
        await().atMost(Duration.ofSeconds(5)).until { redisTemplate.hasKey(codeKey(email)) == false }

        verifyCode(email, code).andExpect {
            status { isBadRequest() }
            jsonPath("\$.code") { value("INVALID_OR_EXPIRED_CODE") }
        }
        assertThat(redisTemplate.hasKey(verifiedKey(email))).isFalse()
    }

    @Test
    fun `다른 이메일의 코드로는 인증할 수 없다`() {
        requestCode("a@example.com")
        requestCode("b@example.com")
        val codeOfA = storedCode("a@example.com")

        // b의 코드가 a의 코드와 우연히 같은 경우(1/900000)를 피하기 위해 b의 코드를 고정한다
        redisTemplate.opsForValue().set(codeKey("b@example.com"), if (codeOfA == "999999") "111111" else "999999")

        verifyCode("b@example.com", codeOfA).andExpect { status { isBadRequest() } }
        assertThat(redisTemplate.hasKey(verifiedKey("b@example.com"))).isFalse()
    }

    @Test
    fun `한 번 사용한 코드는 다시 사용할 수 없다`() {
        requestCode(email)
        val code = storedCode(email)
        verifyCode(email, code).andExpect { status { isOk() } }

        verifyCode(email, code).andExpect {
            status { isBadRequest() }
            jsonPath("\$.code") { value("INVALID_OR_EXPIRED_CODE") }
        }
    }

    @Test
    fun `코드가 비어 있으면 400 VALIDATION_ERROR`() {
        verifyCode(email, "").andExpect {
            status { isBadRequest() }
            jsonPath("\$.code") { value("VALIDATION_ERROR") }
        }
    }
}
