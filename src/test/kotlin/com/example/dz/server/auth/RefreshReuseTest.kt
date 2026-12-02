package com.example.dz.server.auth

import com.example.dz.server.auth.repository.RefreshTokenRepository
import java.security.MessageDigest
import java.time.Duration
import java.util.UUID
import kotlin.test.assertNotEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.post
import org.springframework.transaction.annotation.Transactional

/**
 * A renewal whose answer never reaches the app. The server has already rotated the token, so
 * the app comes back with the one it still holds, which the rotation retired. While the
 * replacement it never received is unused, and the rotation is recent, that is let through
 * once more instead of signing the reader out.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class RefreshReuseTest {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var tokens: RefreshTokenRepository

    private class Session(val access: String, val refresh: String)

    private fun ResultActionsDsl.session(): Session {
        val body = andReturn().response.contentAsString
        return Session(
            Regex("\"token\":\"([^\"]+)\"").find(body)!!.groupValues[1],
            Regex("\"refreshToken\":\"([^\"]+)\"").find(body)!!.groupValues[1],
        )
    }

    private fun signUp(): Session = mockMvc.post("/api/v1/auth/signup") {
        contentType = MediaType.APPLICATION_JSON
        content = """{"name":"Ada","email":"user-${UUID.randomUUID()}@example.com","password":"correct-horse-battery"}"""
    }.session()

    private fun renew(refreshToken: String) = mockMvc.post("/api/v1/auth/refresh") {
        contentType = MediaType.APPLICATION_JSON
        content = """{"refreshToken":"$refreshToken"}"""
    }

    private fun ResultActionsDsl.refused() = andExpect {
        status { isUnauthorized() }
        jsonPath("$.code") { value("InvalidCredentials") }
    }

    /** Moves a rotation back in time, as if its answer had been lost [ago]. */
    private fun rotatedAgo(refreshToken: String, ago: Duration) {
        val digest = MessageDigest.getInstance("SHA-256").digest(refreshToken.toByteArray())
        val stored = tokens.findByTokenHash(digest.joinToString("") { "%02x".format(it) }).get()
        stored.revokedAt = stored.revokedAt!!.minus(ago)
    }

    @Test
    fun `a renewal whose answer was lost can be made again with the old token`() {
        val first = signUp()
        val lost = renew(first.refresh).andExpect { status { isOk() } }.session()

        val retried = renew(first.refresh).andExpect {
            status { isOk() }
            jsonPath("$.token") { exists() }
        }.session()

        assertNotEquals(lost.refresh, retried.refresh)
        // The answer that never arrived is withdrawn, so one copy of the session carries on.
        renew(lost.refresh).refused()
        renew(retried.refresh).andExpect { status { isOk() } }
    }

    @Test
    fun `several lost answers in a row still let the old token back in`() {
        val first = signUp()
        val lostOnce = renew(first.refresh).session()
        val lostTwice = renew(first.refresh).session()

        val retried = renew(first.refresh).andExpect { status { isOk() } }.session()

        renew(lostOnce.refresh).refused()
        renew(lostTwice.refresh).refused()
        renew(retried.refresh).andExpect { status { isOk() } }
    }

    @Test
    fun `a day later the old token is still let back in`() {
        val first = signUp()
        renew(first.refresh)
        rotatedAgo(first.refresh, Duration.ofHours(23))

        renew(first.refresh).andExpect { status { isOk() } }
    }

    @Test
    fun `past the reuse window the old token is refused`() {
        val first = signUp()
        renew(first.refresh)
        rotatedAgo(first.refresh, Duration.ofHours(25))

        renew(first.refresh).refused()
    }

    @Test
    fun `once the replacement has been used the old token is refused`() {
        val first = signUp()
        val second = renew(first.refresh).session()
        renew(second.refresh).andExpect { status { isOk() } }

        renew(first.refresh).refused()
    }

    @Test
    fun `signing out withdraws the old token along with the replacement`() {
        val first = signUp()
        val second = renew(first.refresh).session()

        mockMvc.post("/api/v1/auth/logout") {
            header(HttpHeaders.AUTHORIZATION, "Bearer ${second.access}")
            contentType = MediaType.APPLICATION_JSON
            content = """{"refreshToken":"${second.refresh}"}"""
        }.andExpect { status { isNoContent() } }

        renew(first.refresh).refused()
    }

    @Test
    fun `signing out everywhere withdraws the old token too`() {
        val first = signUp()
        val second = renew(first.refresh).session()

        mockMvc.post("/api/v1/auth/logout") {
            header(HttpHeaders.AUTHORIZATION, "Bearer ${second.access}")
        }.andExpect { status { isNoContent() } }

        renew(first.refresh).refused()
    }

    @Test
    fun `a token revoked rather than rotated is not let back in`() {
        val first = signUp()
        mockMvc.post("/api/v1/auth/logout") {
            header(HttpHeaders.AUTHORIZATION, "Bearer ${first.access}")
            contentType = MediaType.APPLICATION_JSON
            content = """{"refreshToken":"${first.refresh}"}"""
        }.andExpect { status { isNoContent() } }

        renew(first.refresh).refused()
    }
}
