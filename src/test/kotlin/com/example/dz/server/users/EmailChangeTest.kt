package com.example.dz.server.users

import com.example.dz.server.auth.CapturingMailer
import com.example.dz.server.auth.entity.VerificationPurpose
import com.example.dz.server.auth.mail.MailDispatcher
import com.example.dz.server.auth.repository.VerificationCodeRepository
import com.example.dz.server.users.repository.UserRepository
import java.time.Duration
import java.util.UUID
import java.util.concurrent.Executor
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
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
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.transaction.annotation.Transactional

/**
 * Moving an account to a new address: the code goes to the new mailbox, nothing changes until it
 * comes back, and once it does the account signs in with the new address only.
 *
 * The guess cap across committed requests is [com.example.dz.server.auth.GuessCapCommitTest]'s.
 */
@SpringBootTest(properties = ["spring.main.allow-bean-definition-overriding=true"])
@AutoConfigureMockMvc
@Transactional
class EmailChangeTest {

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
    @Autowired private lateinit var codes: VerificationCodeRepository

    private val password = "correct-horse-battery"

    private fun uniqueEmail() = "user-${UUID.randomUUID()}@example.com"

    private class Account(val email: String, val token: String, val refreshToken: String = "")

    private fun account(verified: Boolean = true): Account {
        val email = uniqueEmail()
        val body = mockMvc.post("/api/v1/auth/signup") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"name":"Amelia Hart","email":"$email","password":"$password"}"""
        }.andReturn().response.contentAsString
        users.findByEmailIgnoringCase(email).get().emailVerified = verified
        mailer.clear()
        return Account(
            email,
            Regex("\"token\":\"([^\"]+)\"").find(body)!!.groupValues[1],
            Regex("\"refreshToken\":\"([^\"]+)\"").find(body)!!.groupValues[1],
        )
    }

    private fun start(account: Account, newEmail: String, currentPassword: String? = password) =
        mockMvc.post("/api/v1/users/me/email/change") {
            contentType = MediaType.APPLICATION_JSON
            header(HttpHeaders.AUTHORIZATION, "Bearer ${account.token}")
            content = if (currentPassword == null) {
                """{"newEmail":"$newEmail"}"""
            } else {
                """{"newEmail":"$newEmail","currentPassword":"$currentPassword"}"""
            }
        }

    private fun confirm(account: Account, code: String) =
        mockMvc.post("/api/v1/users/me/email/change/confirm") {
            contentType = MediaType.APPLICATION_JSON
            header(HttpHeaders.AUTHORIZATION, "Bearer ${account.token}")
            content = """{"code":"$code"}"""
        }

    private fun login(email: String) = mockMvc.post("/api/v1/auth/login") {
        contentType = MediaType.APPLICATION_JSON
        content = """{"email":"$email","password":"$password"}"""
    }

    private fun wrongFor(code: String) = if (code == "000000") "111111" else "000000"

    /** Lets a test ask for another code without waiting out the resend cooldown. */
    private fun ageCodes(email: String) {
        val userId = users.findByEmailIgnoringCase(email).get().requireId()
        codes.findAll().filter { it.user.id == userId }.forEach {
            it.createdAt = it.createdAt.minus(Duration.ofMinutes(5))
        }
    }

    @Test
    fun `asking mails a code to the new address and changes nothing yet`() {
        val account = account()
        val newEmail = uniqueEmail()

        start(account, newEmail).andExpect { status { isNoContent() } }

        assertEquals(newEmail, mailer.sent.single().first)
        assertTrue(mailer.lastCode().matches(Regex("\\d{6}")))
        assertTrue(users.findByEmailIgnoringCase(account.email).isPresent)
        assertFalse(users.findByEmailIgnoringCase(newEmail).isPresent)
    }

    @Test
    fun `the code moves the account, which then signs in with the new address only`() {
        val account = account()
        val newEmail = uniqueEmail()
        start(account, newEmail)
        val code = mailer.lastCode()
        mailer.clear()

        confirm(account, code).andExpect {
            status { isOk() }
            jsonPath("$.user.email") { value(newEmail) }
            jsonPath("$.user.emailVerified") { value(true) }
            jsonPath("$.user.hasPassword") { value(true) }
        }

        login(newEmail).andExpect { status { isOk() } }
        login(account.email).andExpect { status { isUnauthorized() } }
        // The session the change was made from carries on.
        mockMvc.get("/api/v1/users/me") {
            header(HttpHeaders.AUTHORIZATION, "Bearer ${account.token}")
        }.andExpect { jsonPath("$.user.email") { value(newEmail) } }
    }

    @Test
    fun `the old address is told where the account went`() {
        val account = account()
        val newEmail = uniqueEmail()
        start(account, newEmail)
        val code = mailer.lastCode()
        mailer.clear()

        confirm(account, code).andExpect { status { isOk() } }

        val (to, subject, text) = mailer.sent.single()
        assertEquals(account.email, to)
        assertEquals("Your dz email was changed", subject)
        assertTrue(newEmail in text)
    }

    @Test
    fun `a wrong password is refused without sending anything`() {
        val account = account()

        start(account, uniqueEmail(), currentPassword = "not-my-password").andExpect {
            status { isForbidden() }
            jsonPath("$.code") { value("WrongPassword") }
        }
        start(account, uniqueEmail(), currentPassword = null).andExpect {
            status { isForbidden() }
            jsonPath("$.code") { value("WrongPassword") }
        }
        assertTrue(mailer.sent.isEmpty())
    }

    @Test
    fun `an account with no password, made through Google, is not asked for one`() {
        val account = account()
        users.findByEmailIgnoringCase(account.email).get().passwordHash = null
        mockMvc.get("/api/v1/users/me") {
            header(HttpHeaders.AUTHORIZATION, "Bearer ${account.token}")
        }.andExpect { jsonPath("$.user.hasPassword") { value(false) } }
        val newEmail = uniqueEmail()

        start(account, newEmail, currentPassword = null).andExpect { status { isNoContent() } }
        confirm(account, mailer.lastCode()).andExpect { status { isOk() } }
        assertTrue(users.findByEmailIgnoringCase(newEmail).isPresent)
    }

    @Test
    fun `the current address, in any case, is not a change`() {
        val account = account()

        start(account, account.email.uppercase()).andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("SameEmail") }
        }
    }

    @Test
    fun `an address another account uses is refused`() {
        val account = account()
        val other = account()

        start(account, other.email.uppercase()).andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("EmailTaken") }
        }
        assertTrue(mailer.sent.isEmpty())
    }

    @Test
    fun `something that is not an address is refused`() {
        start(account(), "not-an-email").andExpect { status { isBadRequest() } }
    }

    @Test
    fun `a wrong code changes nothing and is not mistaken for a lost session`() {
        val account = account()
        start(account, uniqueEmail())
        val code = mailer.lastCode()

        // 400, not 401: the app answers a 401 by refreshing the session and sending the same guess again.
        confirm(account, wrongFor(code)).andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("WrongCode") }
        }
        assertTrue(users.findByEmailIgnoringCase(account.email).isPresent)
    }

    @Test
    fun `a code works once`() {
        val account = account()
        start(account, uniqueEmail())
        val code = mailer.lastCode()
        confirm(account, code).andExpect { status { isOk() } }

        confirm(account, code).andExpect { jsonPath("$.code") { value("WrongCode") } }
    }

    @Test
    fun `with no change waiting, any code is wrong`() {
        confirm(account(), "123456").andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("WrongCode") }
        }
    }

    @Test
    fun `asking again straight away is held back`() {
        val account = account()
        start(account, uniqueEmail()).andExpect { status { isNoContent() } }

        start(account, uniqueEmail()).andExpect {
            status { isTooManyRequests() }
            jsonPath("$.code") { value("TooManyAttempts") }
        }
    }

    @Test
    fun `asking for a different address retires the first one`() {
        val account = account()
        val first = uniqueEmail()
        start(account, first)
        val firstCode = mailer.lastCode()
        ageCodes(account.email)
        val second = uniqueEmail()
        start(account, second).andExpect { status { isNoContent() } }
        val secondCode = mailer.lastCode()

        if (firstCode != secondCode) {
            confirm(account, firstCode).andExpect { jsonPath("$.code") { value("WrongCode") } }
        }
        confirm(account, secondCode).andExpect { jsonPath("$.user.email") { value(second) } }
        assertFalse(users.findByEmailIgnoringCase(first).isPresent)
    }

    @Test
    fun `an address claimed by someone else before the code comes back is refused`() {
        val account = account()
        val newEmail = uniqueEmail()
        start(account, newEmail)
        val code = mailer.lastCode()
        mockMvc.post("/api/v1/auth/signup") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"name":"Someone Else","email":"$newEmail","password":"$password"}"""
        }.andExpect { status { isCreated() } }

        confirm(account, code).andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("EmailTaken") }
        }
        assertTrue(users.findByEmailIgnoringCase(account.email).isPresent)
    }

    @Test
    fun `a password reset code mailed to the old address dies with the change`() {
        val account = account()
        mockMvc.post("/api/v1/auth/password/forgot") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"email":"${account.email}"}"""
        }
        val resetCode = mailer.lastCode()
        val newEmail = uniqueEmail()
        start(account, newEmail)
        confirm(account, mailer.lastCode()).andExpect { status { isOk() } }

        mockMvc.post("/api/v1/auth/password/reset") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"email":"$newEmail","code":"$resetCode","newPassword":"a-different-long-one"}"""
        }.andExpect { status { isUnauthorized() } }
        login(newEmail).andExpect { status { isOk() } }
    }

    @Test
    fun `an account stuck on a mistyped address can move to the right one, which verifies it`() {
        val account = account(verified = false)
        // Still behind the gate for everything else.
        mockMvc.get("/api/v1/users/me") {
            header(HttpHeaders.AUTHORIZATION, "Bearer ${account.token}")
        }.andExpect { jsonPath("$.code") { value("EmailNotVerified") } }
        val newEmail = uniqueEmail()

        start(account, newEmail).andExpect { status { isNoContent() } }
        confirm(account, mailer.lastCode()).andExpect {
            status { isOk() }
            jsonPath("$.user.emailVerified") { value(true) }
        }

        mockMvc.get("/api/v1/users/me") {
            header(HttpHeaders.AUTHORIZATION, "Bearer ${account.token}")
        }.andExpect { status { isOk() } }
        assertTrue(codes.findAll().none { it.purpose == VerificationPurpose.ChangeEmail && it.isUsable() && it.newEmail == newEmail })
    }

    @Test
    fun `the session from before the change can still be renewed`() {
        val account = account()
        val newEmail = uniqueEmail()
        start(account, newEmail)
        confirm(account, mailer.lastCode()).andExpect { status { isOk() } }

        mockMvc.post("/api/v1/auth/refresh") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"refreshToken":"${account.refreshToken}"}"""
        }.andExpect {
            status { isOk() }
            jsonPath("$.user.email") { value(newEmail) }
        }
    }
}
