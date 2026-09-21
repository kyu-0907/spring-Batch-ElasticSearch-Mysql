package com.example.auth.integration

import com.example.auth.support.IntegrationTestSupport
import io.jsonwebtoken.Jwts
import io.jsonwebtoken.security.Keys
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.charset.StandardCharsets

class LoginIntegrationTest : IntegrationTestSupport() {

    private val email = "user@example.com"
    private val password = "P@ssw0rd123"
    private var accountId: Long = 0

    @BeforeEach
    fun registerUser() {
        accountId = registerAccount(email, password)
    }

    private fun loginToken(email: String = this.email, password: String = this.password): String =
        bodyOf(login(email, password).andExpect { status { isOk() } })["accessToken"].asText()

    @Test
    fun `가입한 이메일과 비밀번호로 로그인하면 200과 Bearer 토큰을 받는다`() {
        login(email, password).andExpect {
            status { isOk() }
            jsonPath("\$.accessToken") { isNotEmpty() }
            jsonPath("\$.tokenType") { value("Bearer") }
            jsonPath("\$.expiresIn") { value(3600) }
        }
    }

    @Test
    fun `토큰의 sub는 DB에 저장된 Account id와 같다`() {
        val token = loginToken()

        assertThat(jwtTokenProvider.validateToken(token)).isTrue()
        assertThat(jwtTokenProvider.getAccountIdFromToken(token)).isEqualTo(accountId)
        assertThat(accountRepository.findByEmail(email)!!.id).isEqualTo(accountId)
    }

    @Test
    fun `토큰 payload에는 sub, iat, exp만 있고 만료는 1시간이다`() {
        val token = loginToken()

        val claims = Jwts.parser()
            .verifyWith(Keys.hmacShaKeyFor(secretFromConfig().toByteArray()))
            .build()
            .parseSignedClaims(token)
            .payload

        assertThat(claims.keys).containsExactlyInAnyOrder("sub", "iat", "exp")
        assertThat((claims.expiration.time - claims.issuedAt.time) / 1000).isEqualTo(3600L)
    }

    @Test
    fun `로그인 응답에는 비밀번호나 해시, 이메일이 포함되지 않는다`() {
        val raw = login(email, password).andReturn().response.getContentAsString(StandardCharsets.UTF_8)

        val fields = objectMapper.readTree(raw).fieldNames().asSequence().toList()
        assertThat(fields).containsExactlyInAnyOrder("accessToken", "tokenType", "expiresIn")
        assertThat(raw).doesNotContain(password).doesNotContain(email)
    }

    @Test
    fun `로그인은 세션을 만들지 않는다 (STATELESS)`() {
        login(email, password).andExpect {
            status { isOk() }
            header { doesNotExist("Set-Cookie") }
        }
    }

    @Test
    fun `비밀번호가 틀리면 401 INVALID_CREDENTIALS`() {
        login(email, "wrong-password").andExpect {
            status { isUnauthorized() }
            jsonPath("\$.code") { value("INVALID_CREDENTIALS") }
            jsonPath("\$.accessToken") { doesNotExist() }
        }
    }

    @Test
    fun `가입되지 않은 이메일이면 401 INVALID_CREDENTIALS`() {
        login("nobody@example.com", password).andExpect {
            status { isUnauthorized() }
            jsonPath("\$.code") { value("INVALID_CREDENTIALS") }
        }
    }

    @Test
    fun `없는 이메일과 틀린 비밀번호의 응답 본문이 완전히 같다 (계정 열거 방지)`() {
        val wrongPassword = login(email, "wrong-password").andReturn().response.getContentAsString(StandardCharsets.UTF_8)
        val unknownEmail = login("nobody@example.com", password).andReturn().response.getContentAsString(StandardCharsets.UTF_8)

        assertThat(unknownEmail).isEqualTo(wrongPassword)
    }

    @Test
    fun `다른 계정의 비밀번호로는 로그인할 수 없다`() {
        registerAccount("other@example.com", "OtherP@ss123")

        login(email, "OtherP@ss123").andExpect { status { isUnauthorized() } }
        login("other@example.com", password).andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `비밀번호는 대소문자를 구분한다`() {
        login(email, password.lowercase()).andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `계정마다 다른 sub의 토큰을 받는다`() {
        val otherId = registerAccount("other@example.com", "OtherP@ss123")

        val tokenA = loginToken()
        val tokenB = loginToken("other@example.com", "OtherP@ss123")

        assertThat(jwtTokenProvider.getAccountIdFromToken(tokenA)).isEqualTo(accountId)
        assertThat(jwtTokenProvider.getAccountIdFromToken(tokenB)).isEqualTo(otherId)
        assertThat(otherId).isNotEqualTo(accountId)
    }

    @Test
    fun `같은 계정으로 여러 번 로그인해도 매번 유효한 토큰이 발급된다`() {
        val first = loginToken()
        val second = loginToken()

        assertThat(jwtTokenProvider.validateToken(first)).isTrue()
        assertThat(jwtTokenProvider.validateToken(second)).isTrue()
    }

    @Test
    fun `이메일 형식이 아니거나 비밀번호가 비어 있으면 400 VALIDATION_ERROR`() {
        login("not-an-email", password).andExpect {
            status { isBadRequest() }
            jsonPath("\$.code") { value("VALIDATION_ERROR") }
        }
        login(email, "").andExpect {
            status { isBadRequest() }
            jsonPath("\$.code") { value("VALIDATION_ERROR") }
        }
    }

    @Test
    fun `로그인은 비밀번호 길이 규칙을 적용하지 않고 인증 실패로 응답한다`() {
        login(email, "1234").andExpect {
            status { isUnauthorized() }
            jsonPath("\$.code") { value("INVALID_CREDENTIALS") }
        }
    }

    @Test
    fun `로그인 후에도 계정 정보는 변하지 않는다`() {
        val before = accountRepository.findByEmail(email)!!

        loginToken()

        val after = accountRepository.findByEmail(email)!!
        assertThat(after.id).isEqualTo(before.id)
        assertThat(after.password).isEqualTo(before.password)
        assertThat(accountRepository.count()).isEqualTo(1)
    }

    private fun secretFromConfig(): String =
        org.springframework.test.util.ReflectionTestUtils.getField(jwtTokenProvider, "secretKey") as String
}
