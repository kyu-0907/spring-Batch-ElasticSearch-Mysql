package com.example.auth.security

import io.jsonwebtoken.Jwts
import io.jsonwebtoken.security.Keys
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.util.Date
import javax.crypto.SecretKey

@Component
class JwtTokenProvider {

    @Value("\${jwt.secret}")
    private lateinit var secretKey: String

    @Value("\${jwt.expiration}")
    val expirationTime: Long = 0

    val expiresInSeconds: Long
        get() = expirationTime / 1000

    fun generateToken(accountId: Long): String {
        val key: SecretKey = Keys.hmacShaKeyFor(secretKey.toByteArray())
        val now = Date()
        val expiryDate = Date(now.time + expirationTime)

        return Jwts.builder()
            .subject(accountId.toString())
            .issuedAt(now)
            .expiration(expiryDate)
            .signWith(key)
            .compact()
    }

    fun getAccountIdFromToken(token: String): Long {
        val key: SecretKey = Keys.hmacShaKeyFor(secretKey.toByteArray())
        return Jwts.parser()
            .verifyWith(key)
            .build()
            .parseSignedClaims(token)
            .payload
            .subject
            .toLong()
    }

    fun validateToken(token: String): Boolean {
        return try {
            val key: SecretKey = Keys.hmacShaKeyFor(secretKey.toByteArray())
            Jwts.parser().verifyWith(key).build().parseSignedClaims(token)
            true
        } catch (e: Exception) {
            false
        }
    }
}
