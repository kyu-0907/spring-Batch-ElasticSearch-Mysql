package com.example.auth.repository

import com.example.auth.domain.Account
import org.springframework.data.jpa.repository.JpaRepository

interface AccountRepository : JpaRepository<Account, Long> {
    fun existsByEmail(email: String): Boolean

    fun findByEmail(email: String): Account?
}
