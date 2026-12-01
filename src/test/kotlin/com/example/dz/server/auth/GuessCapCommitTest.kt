package com.example.dz.server.auth

import com.example.dz.server.auth.mail.MailDispatcher
import com.example.dz.server.users.repository.UserRepository
import java.util.UUID
import java.util.concurrent.Executor
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.core.task.SyncTaskExecutor
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post

/**
 * The guess cap has to hold across requests that each commit, as they do in production.
 *
 * Deliberately *not* `@Transactional`, unlike the other auth tests. Inside one test-wide
 * transaction every request shares a persistence context, so a wrong guess that the request's own
 * transaction rolled back still looks counted to the next request — and the cap appears to work
 * even when no guess is ever saved. Here each request commits or rolls back on its own, so a
 * counter that does not survive a refusal shows up as a cap that never trips.
 *
 * Accounts are made for real, so each test removes its own afterwards.
 */
@SpringBootTest(properties = ["spring.main.allow-bean-definition-overriding=true"])
@AutoConfigureMockMvc
class GuessCapCommitTest {

    @TestConfiguration
    class Mail {
        @Bean
        @Primary
        fun capturingMailer() = CapturingMailer()

        @Bean(MailDispatcher.MAIL_EXECUTOR)
        fun mailExecutor(): Executor = SyncTaskExecutor()
    }

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var mailer: CapturingMailer
    @Autowired private lateinit var users: UserRepository

    private val created = mutableListOf<String>()

    @AfterEach
    fun removeAccounts() {
        created.forEach { email -> users.findByEmailIgnoringCase(email).ifPresent(users::delete) }
    }

    private var lastToken = ""

    private fun newAccount(): Pair<String, String> {
        val email = "cap-${UUID.randomUUID()}@example.com"
        created += email
        mailer.clear()
        val body = mockMvc.post("/api/v1/auth/signup") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"name":"Ada Lovelace","email":"$email","password":"correct-horse-battery"}"""
        }.andExpect { status { isCreated() } }.andReturn().response.contentAsString
        lastToken = Regex("\"token\":\"([^\"]+)\"").find(body)!!.groupValues[1]
        return email to mailer.lastCode()
    }

    private fun wrongFor(code: String) = if (code == "000000") "111111" else "000000"

    @Test
    fun `wrong confirmation guesses are counted even though each one is refused`() {
        val (email, code) = newAccount()

        repeat(5) {
            mockMvc.post("/api/v1/auth/verify") {
                contentType = MediaType.APPLICATION_JSON
                content = """{"email":"$email","code":"${wrongFor(code)}"}"""
            }.andExpect { status { isUnauthorized() } }
        }

        // Five wrong guesses have used the code up, so even the right one is refused.
        mockMvc.post("/api/v1/auth/verify") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"email":"$email","code":"$code"}"""
        }.andExpect { status { isTooManyRequests() } }
    }

    @Test
    fun `wrong reset guesses are counted even though each one is refused`() {
        val (email, _) = newAccount()
        mailer.clear()
        mockMvc.post("/api/v1/auth/password/forgot") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"email":"$email"}"""
        }.andExpect { status { isNoContent() } }
        val code = mailer.lastCode()

        repeat(5) {
            mockMvc.post("/api/v1/auth/password/reset") {
                contentType = MediaType.APPLICATION_JSON
                content = """{"email":"$email","code":"${wrongFor(code)}","newPassword":"a-different-long-one"}"""
            }.andExpect { status { isUnauthorized() } }
        }

        mockMvc.post("/api/v1/auth/password/reset") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"email":"$email","code":"$code","newPassword":"a-different-long-one"}"""
        }.andExpect { status { isTooManyRequests() } }
    }

    @Test
    fun `wrong email-change guesses are counted even though each one is refused`() {
        val (email, _) = newAccount()
        val token = lastToken
        val newEmail = "cap-${UUID.randomUUID()}@example.com"
        created += newEmail
        mailer.clear()
        mockMvc.post("/api/v1/users/me/email/change") {
            contentType = MediaType.APPLICATION_JSON
            header(HttpHeaders.AUTHORIZATION, "Bearer $token")
            content = """{"newEmail":"$newEmail","currentPassword":"correct-horse-battery"}"""
        }.andExpect { status { isNoContent() } }
        val code = mailer.lastCode()

        repeat(5) {
            mockMvc.post("/api/v1/users/me/email/change/confirm") {
                contentType = MediaType.APPLICATION_JSON
                header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                content = """{"code":"${wrongFor(code)}"}"""
            }.andExpect { status { isBadRequest() } }
        }

        mockMvc.post("/api/v1/users/me/email/change/confirm") {
            contentType = MediaType.APPLICATION_JSON
            header(HttpHeaders.AUTHORIZATION, "Bearer $token")
            content = """{"code":"$code"}"""
        }.andExpect {
            status { isTooManyRequests() }
            jsonPath("$.code") { value("TooManyAttempts") }
        }
        // Still on the old address.
        kotlin.test.assertTrue(users.findByEmailIgnoringCase(email).isPresent)
    }
}
