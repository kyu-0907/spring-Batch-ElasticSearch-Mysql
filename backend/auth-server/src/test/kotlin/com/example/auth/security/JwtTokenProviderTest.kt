package com.example.auth.security

import io.jsonwebtoken.ExpiredJwtException
import io.jsonwebtoken.Jwts
import io.jsonwebtoken.security.Keys
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.test.util.ReflectionTestUtils

class JwtTokenProviderTest {

    private val secret = "test-secret-key-for-jwt-token-provider-must-be-long-enough-for-hmac"
    private lateinit var provider: JwtTokenProvider

    @BeforeEach
    fun setUp() {
        provider = providerWith(secret, 3_600_000L)
    }

    private fun providerWith(secret: String, expirationMillis: Long) = JwtTokenProvider().also {
        ReflectionTestUtils.setField(it, "secretKey", secret)
        ReflectionTestUtils.setField(it, "expirationTime", expirationMillis)
    }

    @Test
    fun `발급한 토큰에서 Account id를 꺼낼 수 있다`() {
        val token = provider.generateToken(42L)

        assertThat(provider.getAccountIdFromToken(token)).isEqualTo(42L)
    }

    @Test
    fun `토큰은 header, payload, signature 세 부분으로 구성된다`() {
        val token = provider.generateToken(1L)

        assertThat(token.split(".")).hasSize(3)
    }

    @Test
    fun `payload에는 sub, iat, exp만 들어가고 이메일 등 다른 정보는 없다`() {
        val token = provider.generateToken(1L)

        val claims = Jwts.parser()
            .verifyWith(Keys.hmacShaKeyFor(secret.toByteArray()))
            .build()
            .parseSignedClaims(token)
            .payload

        assertThat(claims.keys).containsExactlyInAnyOrder("sub", "iat", "exp")
        assertThat(claims.subject).isEqualTo("1")
    }

    @Test
    fun `만료 시각은 발급 시각에서 expiration 만큼 뒤이다`() {
        val token = provider.generateToken(1L)

        val claims = Jwts.parser()
            .verifyWith(Keys.hmacShaKeyFor(secret.toByteArray()))
            .build()
            .parseSignedClaims(token)
            .payload

        val ttlSeconds = (claims.expiration.time - claims.issuedAt.time) / 1000
        assertThat(ttlSeconds).isEqualTo(3600L)
    }

    @Test
    fun `expiresInSeconds는 밀리초 설정을 초로 변환한 값이다`() {
        assertThat(provider.expiresInSeconds).isEqualTo(3600L)
    }

    @Test
    fun `정상 토큰은 validateToken이 true이다`() {
        assertThat(provider.validateToken(provider.generateToken(1L))).isTrue()
    }

    @Test
    fun `만료된 토큰은 validateToken이 false이고 id 추출 시 예외가 발생한다`() {
        val expired = providerWith(secret, -1_000L).generateToken(1L)

        assertThat(provider.validateToken(expired)).isFalse()
        assertThrows<ExpiredJwtException> { provider.getAccountIdFromToken(expired) }
    }

    @Test
    fun `다른 키로 서명된 토큰은 유효하지 않다`() {
        val otherKeyToken = providerWith("another-secret-key-for-jwt-token-provider-must-be-long-enough", 3_600_000L)
            .generateToken(1L)

        assertThat(provider.validateToken(otherKeyToken)).isFalse()
    }

    @Test
    fun `payload를 바꿔치기한 토큰은 유효하지 않다`() {
        val (header, _, signature) = provider.generateToken(1L).split(".")
        val (_, otherPayload, _) = provider.generateToken(2L).split(".")

        val forged = "$header.$otherPayload.$signature"

        assertThat(provider.validateToken(forged)).isFalse()
    }

    @Test
    fun `JWT 형식이 아닌 문자열은 유효하지 않다`() {
        assertThat(provider.validateToken("not-a-jwt")).isFalse()
        assertThat(provider.validateToken("")).isFalse()
    }
}
