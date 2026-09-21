package com.example.auth.support

import org.springframework.test.context.DynamicPropertyRegistry
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.MySQLContainer
import org.testcontainers.utility.DockerImageName

/**
 * 통합 테스트 전체가 공유하는 MySQL/Redis 컨테이너 (싱글턴 컨테이너 패턴).
 * 처음 접근할 때 한 번만 기동하고, JVM 종료 시 Testcontainers(Ryuk)가 정리한다.
 */
object TestContainers {

    val mysql: MySQLContainer<*> = MySQLContainer<Nothing>("mysql:8.0").apply {
        withDatabaseName("authdb")
        withUsername("authuser")
        withPassword("authpass")
        start()
    }

    val redis: GenericContainer<*> = GenericContainer<Nothing>(DockerImageName.parse("redis:7.2-alpine")).apply {
        withExposedPorts(6379)
        start()
    }

    fun registerMysql(registry: DynamicPropertyRegistry) {
        registry.add("spring.datasource.url") { mysql.jdbcUrl }
        registry.add("spring.datasource.username") { mysql.username }
        registry.add("spring.datasource.password") { mysql.password }
    }

    fun registerRedis(registry: DynamicPropertyRegistry) {
        registry.add("spring.data.redis.host") { redis.host }
        registry.add("spring.data.redis.port") { redis.getMappedPort(6379) }
    }
}
