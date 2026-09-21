package com.example.auth.service

import com.example.auth.domain.Account
import com.example.auth.dto.LoginRequest
import com.example.auth.dto.LoginResponse
import com.example.auth.dto.SignupRequest
import com.example.auth.dto.SignupResponse
import com.example.auth.exception.EmailAlreadyExistsException
import com.example.auth.exception.EmailNotVerifiedException
import com.example.auth.exception.InvalidCredentialsException
import com.example.auth.repository.AccountRepository
import com.example.auth.security.JwtTokenProvider
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class AuthService(
    private val accountRepository: AccountRepository,
    private val passwordEncoder: PasswordEncoder,
    private val emailVerificationService: EmailVerificationService,
    private val jwtTokenProvider: JwtTokenProvider
) {

    // 가입되지 않은 이메일로 로그인할 때도 matches()를 한 번 수행해, 응답 시간 차이로 가입 여부를 추측하지 못하게 한다.
    private val dummyPasswordHash: String = passwordEncoder.encode("dummy-password-for-timing")

    fun requestEmailVerification(email: String) {
        if (accountRepository.existsByEmail(email)) {
            throw EmailAlreadyExistsException(email)
        }
        emailVerificationService.sendVerificationCode(email)
    }

    fun verifyEmail(email: String, code: String) {
        emailVerificationService.verifyCode(email, code)
    }

    @Transactional
    fun signup(request: SignupRequest): SignupResponse {
        if (!emailVerificationService.isVerified(request.email)) {
            throw EmailNotVerifiedException(request.email)
        }
        if (accountRepository.existsByEmail(request.email)) {
            throw EmailAlreadyExistsException(request.email)
        }

        // existsByEmail 검사 이후 같은 이메일이 동시에 가입되면 DB unique 제약에서 걸리므로 중복 가입으로 변환한다.
        val account = try {
            accountRepository.save(
                Account(
                    email = request.email,
                    password = passwordEncoder.encode(request.password)
                )
            )
        } catch (e: DataIntegrityViolationException) {
            throw EmailAlreadyExistsException(request.email)
        }

        emailVerificationService.clearVerified(request.email)

        return SignupResponse(
            id = account.id!!,
            email = account.email,
            createdAt = account.createdAt
        )
    }

    @Transactional(readOnly = true)
    fun login(request: LoginRequest): LoginResponse {
        val account = accountRepository.findByEmail(request.email)
        val passwordMatches = passwordEncoder.matches(request.password, account?.password ?: dummyPasswordHash)
        if (account == null || !passwordMatches) {
            throw InvalidCredentialsException()
        }

        return LoginResponse(
            accessToken = jwtTokenProvider.generateToken(account.id!!),
            expiresIn = jwtTokenProvider.expiresInSeconds
        )
    }
}
