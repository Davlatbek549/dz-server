package com.example.dz.server.users.service

import com.example.dz.server.auth.entity.VerificationPurpose
import com.example.dz.server.auth.exception.AuthErrorCode
import com.example.dz.server.auth.exception.AuthException
import com.example.dz.server.auth.mail.MailDispatcher
import com.example.dz.server.auth.repository.VerificationCodeRepository
import com.example.dz.server.auth.verification.VerificationService
import com.example.dz.server.users.dto.ProfileCounts
import com.example.dz.server.users.dto.ProfileResponse
import com.example.dz.server.users.dto.StartEmailChangeRequest
import com.example.dz.server.users.entity.User
import com.example.dz.server.users.exception.ProfileErrorCode
import com.example.dz.server.users.exception.ProfileException
import com.example.dz.server.users.exception.UserNotFoundException
import com.example.dz.server.users.mapper.toProfileResponse
import com.example.dz.server.users.repository.UserRepository
import java.time.Instant
import java.util.UUID
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Moves an account to a new email address, in two steps.
 *
 * [start] mails a code to the new address and changes nothing else. [confirm] spends that code,
 * which proves the new mailbox is read, and only then switches the address. Sessions are untouched
 * either way: tokens name the account by id, and a Google sign-in finds the account through its
 * linked Google identity first, so neither depends on the address.
 *
 * Code refusals come back from [VerificationService] as [AuthException]s, which on the auth
 * endpoints mean "sign in again". Here the reader is signed in and the app treats a 401 as an
 * expired session, so they are translated into [ProfileException]s the Edit Profile flow can show.
 */
@Service
@Transactional
class EmailChangeService(
    private val users: UserRepository,
    private val codes: VerificationCodeRepository,
    private val verification: VerificationService,
    private val passwordEncoder: PasswordEncoder,
    private val mail: MailDispatcher,
) {

    fun start(userId: UUID, request: StartEmailChangeRequest) {
        val user = requireUser(userId)
        val newEmail = request.newEmail.trim()

        if (newEmail.equals(user.email, ignoreCase = true)) {
            throw ProfileException(ProfileErrorCode.SameEmail, "That's already your email")
        }
        user.passwordHash?.let { hash ->
            val given = request.currentPassword
            if (given.isNullOrEmpty() || !passwordEncoder.matches(given, hash)) {
                throw ProfileException(ProfileErrorCode.WrongPassword, "Your password is incorrect")
            }
        }
        // Said plainly, unlike on the signed-out endpoints: sign-up already answers this question
        // for anyone, and this caller has proven who they are.
        if (users.existsByEmailIgnoringCase(newEmail)) {
            throw ProfileException(ProfileErrorCode.EmailTaken, "Another account already uses that email")
        }

        translatingCodeRefusals {
            verification.issueAndSend(user, VerificationPurpose.ChangeEmail, newEmail)
        }
    }

    /**
     * Spends the code and moves the account to the address it was issued for.
     *
     * A wrong code is still counted towards the cap, so the refusals here must not roll back:
     * see [VerificationService]. Nothing else is written before the code is spent, and a code
     * spent on an address someone else has claimed since is gone — the reader starts again.
     */
    @Transactional(noRollbackFor = [ProfileException::class, AuthException::class])
    fun confirm(userId: UUID, code: String): ProfileResponse {
        val user = requireUser(userId)
        val spent = translatingCodeRefusals {
            verification.consume(user, VerificationPurpose.ChangeEmail, code.trim())
        }
        val newEmail = checkNotNull(spent.newEmail) { "A ChangeEmail code was issued without an address" }
        val oldEmail = user.email

        if (users.existsByEmailIgnoringCase(newEmail)) {
            throw ProfileException(ProfileErrorCode.EmailTaken, "Another account already uses that email")
        }

        user.email = newEmail
        // The code just proved this mailbox, which is all "verified" has ever meant.
        user.emailVerified = true
        // A reset code still waiting in the old mailbox would let whoever reads it set a new
        // password on an account that has just moved away from that address.
        codes.consumeAllForUser(user.requireId(), VerificationPurpose.ResetPassword, Instant.now())

        // Flushed here so a sign-up that claimed the address a moment ago fails as a conflict the
        // app understands, not a 500 at commit.
        try {
            users.saveAndFlush(user)
        } catch (race: DataIntegrityViolationException) {
            throw ProfileException(ProfileErrorCode.EmailTaken, "Another account already uses that email")
        }

        tellOldAddress(user, oldEmail, newEmail)
        return user.toProfileResponse(ProfileCounts.NONE)
    }

    /**
     * Lets the previous mailbox know, so a change the owner did not make does not go unnoticed. The
     * new address is given in full: it is what the owner now signs in with, and they need it to
     * get back in and undo the change.
     */
    private fun tellOldAddress(user: User, oldEmail: String, newEmail: String) {
        val advice = "If you did not make this change, sign in to dz with that address and your password, " +
            "change your email back, and change your password."
        mail.dispatch(
            to = oldEmail,
            subject = "Your dz email was changed",
            html = """
                <div style="font-family:system-ui,sans-serif;color:#201e1d;background:#f5ead8;padding:32px">
                  <p>Hi ${user.name.escapeHtml()},</p>
                  <p>Your dz account now signs in with ${newEmail.escapeHtml()} instead of this address.</p>
                  <p>$advice</p>
                </div>
            """.trimIndent(),
            text = "Your dz account now signs in with $newEmail instead of this address. $advice",
        )
    }

    private inline fun <T> translatingCodeRefusals(block: () -> T): T =
        try {
            block()
        } catch (refusal: AuthException) {
            throw when (refusal.code) {
                AuthErrorCode.TooManyAttempts ->
                    ProfileException(ProfileErrorCode.TooManyAttempts, "Too many attempts, please try again later")
                else -> ProfileException(ProfileErrorCode.WrongCode, "That code is not right")
            }
        }

    private fun requireUser(userId: UUID): User =
        users.findById(userId).orElseThrow { UserNotFoundException(userId) }

    private fun String.escapeHtml(): String = this
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
}
