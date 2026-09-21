package com.example.auth.integration

import com.example.auth.domain.Account
import com.example.auth.repository.AccountRepository
import com.example.auth.support.TestContainers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.time.LocalDateTime

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class AccountRepositoryIntegrationTest {

    @Autowired
    private lateinit var accountRepository: AccountRepository

    @Autowired
    private lateinit var jdbcTemplate: JdbcTemplate

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun containerProperties(registry: DynamicPropertyRegistry) = TestContainers.registerMysql(registry)
    }

    @Test
    fun `저장하면 id가 자동 생성되고 createdAt이 채워진다`() {
        val before = LocalDateTime.now().minusSeconds(1)

        val saved = accountRepository.saveAndFlush(Account("user@example.com", "hashed"))

        assertThat(saved.id).isNotNull().isPositive()
        assertThat(saved.createdAt).isAfter(before)
    }

    @Test
    fun `id는 저장할 때마다 증가한다`() {
        val first = accountRepository.saveAndFlush(Account("a@example.com", "hashed"))
        val second = accountRepository.saveAndFlush(Account("b@example.com", "hashed"))

        assertThat(second.id!!).isGreaterThan(first.id!!)
    }

    @Test
    fun `이메일로 계정을 조회할 수 있다`() {
        val saved = accountRepository.saveAndFlush(Account("user@example.com", "hashed"))

        val found = accountRepository.findByEmail("user@example.com")

        assertThat(found).isNotNull()
        assertThat(found!!.id).isEqualTo(saved.id)
        assertThat(found.password).isEqualTo("hashed")
    }

    @Test
    fun `없는 이메일은 null을 반환한다`() {
        assertThat(accountRepository.findByEmail("nobody@example.com")).isNull()
    }

    @Test
    fun `existsByEmail은 가입 여부를 정확히 알려준다`() {
        accountRepository.saveAndFlush(Account("user@example.com", "hashed"))

        assertThat(accountRepository.existsByEmail("user@example.com")).isTrue()
        assertThat(accountRepository.existsByEmail("nobody@example.com")).isFalse()
    }

    @Test
    fun `같은 이메일을 두 번 저장하면 unique 제약 위반이 발생한다`() {
        accountRepository.saveAndFlush(Account("user@example.com", "hashed"))

        assertThrows<DataIntegrityViolationException> {
            accountRepository.saveAndFlush(Account("user@example.com", "another-hash"))
        }
    }

    @Test
    fun `테이블명은 accounts이고 이전 users 테이블은 만들어지지 않는다`() {
        val tables = jdbcTemplate.queryForList(
            "select table_name from information_schema.tables where table_schema = database()",
            String::class.java
        ).map { it.lowercase() }

        assertThat(tables).contains("accounts").doesNotContain("users")
    }

    @Test
    fun `스키마는 email, password, created_at이 NOT NULL이고 email에 unique 인덱스가 있다`() {
        val nullable = jdbcTemplate.queryForList(
            """
            select column_name, is_nullable from information_schema.columns
            where table_schema = database() and table_name = 'accounts'
            """.trimIndent()
        ).associate { (it["COLUMN_NAME"] as String).lowercase() to it["IS_NULLABLE"] as String }

        assertThat(nullable).containsEntry("email", "NO")
            .containsEntry("password", "NO")
            .containsEntry("created_at", "NO")
            .containsEntry("id", "NO")

        val uniqueEmailIndexes = jdbcTemplate.queryForObject(
            """
            select count(*) from information_schema.statistics
            where table_schema = database() and table_name = 'accounts'
              and column_name = 'email' and non_unique = 0
            """.trimIndent(),
            Int::class.java
        )
        assertThat(uniqueEmailIndexes).isGreaterThanOrEqualTo(1)
    }
}
