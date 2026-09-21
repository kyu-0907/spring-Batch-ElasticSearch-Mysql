package com.example.auth.integration

import com.example.auth.domain.Account
import com.example.auth.support.IntegrationTestSupport
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.awaitility.Awaitility.await
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class SignupIntegrationTest : IntegrationTestSupport() {

    private val email = "user@example.com"
    private val password = "P@ssw0rd123"

    @Test
    fun `인증을 마친 이메일로 가입하면 201이고 계정이 DB에 저장된다`() {
        completeEmailVerification(email)

        val body = bodyOf(
            signup(email, password).andExpect {
                status { isCreated() }
                jsonPath("\$.email") { value(email) }
                jsonPath("\$.createdAt") { exists() }
            }
        )

        val saved = accountRepository.findByEmail(email)
        assertThat(saved).isNotNull()
        assertThat(body["id"].asLong()).isEqualTo(saved!!.id)
        assertThat(accountRepository.count()).isEqualTo(1)
    }

    @Test
    fun `응답에는 비밀번호나 해시가 포함되지 않는다`() {
        completeEmailVerification(email)

        val body = bodyOf(signup(email, password).andExpect { status { isCreated() } })

        assertThat(body.fieldNames().asSequence().toList()).containsExactlyInAnyOrder("id", "email", "createdAt")
        assertThat(body.toString()).doesNotContain(password)
    }

    @Test
    fun `비밀번호는 평문이 아니라 BCrypt 해시로 저장되고 원래 비밀번호와 매칭된다`() {
        registerAccount(email, password)

        val saved = accountRepository.findByEmail(email)!!
        assertThat(saved.password).isNotEqualTo(password)
        assertThat(saved.password).startsWith("\$2")
        assertThat(passwordEncoder.matches(password, saved.password)).isTrue()
        assertThat(passwordEncoder.matches("wrong-password", saved.password)).isFalse()
    }

    @Test
    fun `같은 비밀번호라도 계정마다 해시가 다르다 (salt)`() {
        registerAccount("a@example.com", password)
        registerAccount("b@example.com", password)

        val hashA = accountRepository.findByEmail("a@example.com")!!.password
        val hashB = accountRepository.findByEmail("b@example.com")!!.password
        assertThat(hashA).isNotEqualTo(hashB)
    }

    @Test
    fun `가입이 끝나면 Redis의 인증 상태가 모두 정리된다`() {
        registerAccount(email, password)

        assertThat(redisTemplate.hasKey(verifiedKey(email))).isFalse()
        assertThat(redisTemplate.hasKey(codeKey(email))).isFalse()
    }

    @Test
    fun `이메일 인증 없이 가입하면 400 EMAIL_NOT_VERIFIED이고 저장되지 않는다`() {
        signup(email, password).andExpect {
            status { isBadRequest() }
            jsonPath("\$.code") { value("EMAIL_NOT_VERIFIED") }
        }

        assertThat(accountRepository.count()).isZero()
    }

    @Test
    fun `코드만 요청하고 확인하지 않은 상태로 가입하면 400 EMAIL_NOT_VERIFIED`() {
        requestCode(email).andExpect { status { isOk() } }

        signup(email, password).andExpect {
            status { isBadRequest() }
            jsonPath("\$.code") { value("EMAIL_NOT_VERIFIED") }
        }
        assertThat(accountRepository.count()).isZero()
    }

    @Test
    fun `인증 완료 상태가 만료된 뒤에는 가입할 수 없다`() {
        completeEmailVerification(email)
        redisTemplate.expire(verifiedKey(email), Duration.ofSeconds(1))
        await().atMost(Duration.ofSeconds(5)).until { redisTemplate.hasKey(verifiedKey(email)) == false }

        signup(email, password).andExpect {
            status { isBadRequest() }
            jsonPath("\$.code") { value("EMAIL_NOT_VERIFIED") }
        }
        assertThat(accountRepository.count()).isZero()
    }

    @Test
    fun `다른 이메일을 인증한 상태로는 가입할 수 없다`() {
        completeEmailVerification("verified@example.com")

        signup("other@example.com", password).andExpect {
            status { isBadRequest() }
            jsonPath("\$.code") { value("EMAIL_NOT_VERIFIED") }
        }
        assertThat(accountRepository.count()).isZero()
    }

    @Test
    fun `한 번의 인증으로 두 번 가입할 수 없다`() {
        registerAccount(email, password)

        signup(email, "AnotherP@ss1").andExpect {
            status { isBadRequest() }
            jsonPath("\$.code") { value("EMAIL_NOT_VERIFIED") }
        }
        assertThat(accountRepository.count()).isEqualTo(1)
    }

    @Test
    fun `인증 후 그 사이 같은 이메일이 먼저 가입되었으면 409이고 기존 계정은 그대로다`() {
        completeEmailVerification(email)
        accountRepository.saveAndFlush(Account(email, "existing-hash"))

        signup(email, password).andExpect {
            status { isConflict() }
            jsonPath("\$.code") { value("EMAIL_ALREADY_EXISTS") }
        }

        assertThat(accountRepository.count()).isEqualTo(1)
        assertThat(accountRepository.findByEmail(email)!!.password).isEqualTo("existing-hash")
    }

    @Test
    fun `이미 가입된 이메일은 인증 코드 요청 단계에서 막힌다`() {
        registerAccount(email, password)

        requestCode(email).andExpect {
            status { isConflict() }
            jsonPath("\$.code") { value("EMAIL_ALREADY_EXISTS") }
        }
    }

    @Test
    fun `비밀번호가 8자 미만이면 400 VALIDATION_ERROR이고 인증 상태는 유지된다`() {
        completeEmailVerification(email)

        signup(email, "1234567").andExpect {
            status { isBadRequest() }
            jsonPath("\$.code") { value("VALIDATION_ERROR") }
        }

        assertThat(accountRepository.count()).isZero()
        assertThat(redisTemplate.hasKey(verifiedKey(email))).isTrue()
    }

    @Test
    fun `비밀번호가 65자면 400 VALIDATION_ERROR`() {
        completeEmailVerification(email)

        signup(email, "a".repeat(65)).andExpect {
            status { isBadRequest() }
            jsonPath("\$.code") { value("VALIDATION_ERROR") }
        }
        assertThat(accountRepository.count()).isZero()
    }

    @Test
    fun `비밀번호 길이 경계값 8자와 64자는 가입할 수 있다`() {
        registerAccount("min@example.com", "a".repeat(8))
        registerAccount("max@example.com", "a".repeat(64))

        assertThat(accountRepository.count()).isEqualTo(2)
        assertThat(passwordEncoder.matches("a".repeat(64), accountRepository.findByEmail("max@example.com")!!.password)).isTrue()
    }

    @Test
    fun `이메일 형식이 잘못되었거나 비어 있으면 400 VALIDATION_ERROR`() {
        signup("not-an-email", password).andExpect {
            status { isBadRequest() }
            jsonPath("\$.code") { value("VALIDATION_ERROR") }
        }
        signup("", password).andExpect {
            status { isBadRequest() }
            jsonPath("\$.code") { value("VALIDATION_ERROR") }
        }
    }

    @Test
    fun `같은 이메일로 동시에 가입을 시도해도 계정은 하나만 생긴다`() {
        completeEmailVerification(email)
        val executor = Executors.newFixedThreadPool(2)
        val startGate = CountDownLatch(1)

        try {
            val futures = (1..2).map {
                executor.submit<Int?> {
                    startGate.await()
                    runCatching {
                        signup(email, password).andReturn().response.status
                    }.getOrNull() // 처리되지 않은 예외로 끝난 요청은 null
                }
            }
            startGate.countDown()
            val statuses = futures.map { it.get(30, TimeUnit.SECONDS) }

            assertThat(accountRepository.count()).isEqualTo(1)
            assertThat(statuses.count { it == 201 }).isEqualTo(1)
            // 나머지 한 요청은 500(처리되지 않은 예외)이 아니라 정상적인 거절(400 또는 409)이어야 한다
            assertThat(statuses.filter { it != 201 }).allMatch { it == 400 || it == 409 }
        } finally {
            executor.shutdownNow()
        }
    }
}
