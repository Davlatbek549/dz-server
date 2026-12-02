package com.example.dz.server.auth.service

import com.example.dz.server.auth.entity.RefreshToken
import com.example.dz.server.auth.exception.AuthException
import com.example.dz.server.auth.jwt.JwtProperties
import com.example.dz.server.auth.repository.RefreshTokenRepository
import com.example.dz.server.users.entity.User
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import java.util.UUID
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Refresh tokens are opaque random strings rather than JWTs: their whole point
 * is being revocable, which means every use is a database lookup anyway, and a
 * random string carries no readable claims if it leaks.
 */
@Service
@Transactional
class RefreshTokenService(
    private val repository: RefreshTokenRepository,
    private val properties: JwtProperties,
) {
    private val random = SecureRandom()
    private val log = LoggerFactory.getLogger(javaClass)

    fun issue(user: User): String = issueToken(user).second

    private fun issueToken(user: User): Pair<RefreshToken, String> {
        val rawToken = generateRawToken()
        val token = repository.save(
            RefreshToken(
                user = user,
                tokenHash = hash(rawToken),
                expiresAt = Instant.now().plus(properties.refreshTokenTtl),
            )
        )
        return token to rawToken
    }

    /**
     * Consumes [rawToken] and returns its owner with a freshly issued replacement.
     *
     * Rotating on every use means a stolen refresh token is only good until the
     * real client refreshes next, at which point the stolen copy stops working.
     *
     * One exception keeps rotation from signing people out for nothing. If the answer to a
     * renewal never reaches the client (the app was paused mid-request, or gave up waiting on a
     * server that was still waking), the client still holds the token this retired, and the
     * replacement sits unused. So a retired token renews once more when its replacement has
     * never been used and the rotation was less than [JwtProperties.refreshReuseWindow] ago.
     * The unused replacement is withdrawn, so only one copy of the session carries on.
     * Once the replacement has been used, or anything revoked it (logout, password reset),
     * the retired token is refused as before.
     */
    fun rotate(rawToken: String): Pair<User, String> {
        val stored = repository.findByTokenHash(hash(rawToken)).orElse(null)
        if (stored == null) {
            log.warn("Refresh refused: no such token")
            throw AuthException.invalidCredentials()
        }

        val now = Instant.now()
        val unusedReplacement = if (stored.isUsable(now)) null else lostAnswerReplacement(stored, now)
        if (!stored.isUsable(now) && unusedReplacement == null) {
            // A refusal signs the reader out on their device, so the reason is worth having when
            // someone asks why. Ids and times only: the token itself never reaches the log.
            log.warn(
                "Refresh refused for user {}: token {} issued {} {}",
                stored.user.id,
                stored.id,
                stored.createdAt,
                refusalReason(stored, now),
            )
            throw AuthException.invalidCredentials()
        }

        val user = stored.user
        if (!user.enabled) throw AuthException.userDisabled()

        if (unusedReplacement != null) {
            unusedReplacement.revokedAt = now
            log.info(
                "Refresh for user {} reused token {}, retired {}: its replacement {} was never used, so it is withdrawn",
                user.id,
                stored.id,
                stored.revokedAt,
                unusedReplacement.id,
            )
        } else {
            stored.revokedAt = now
        }
        val (replacement, raw) = issueToken(user)
        stored.replacedBy = replacement
        return user to raw
    }

    /**
     * The replacement [stored] was rotated into, when that rotation's answer may simply have
     * been lost: never used, not revoked, and recent enough. `null` otherwise.
     */
    private fun lostAnswerReplacement(stored: RefreshToken, now: Instant): RefreshToken? {
        val retiredAt = stored.revokedAt ?: return null
        val replacement = stored.replacedBy ?: return null
        val withinWindow = retiredAt.plus(properties.refreshReuseWindow).isAfter(now)
        return replacement.takeIf { withinWindow && stored.expiresAt.isAfter(now) && it.isUsable(now) }
    }

    private fun refusalReason(stored: RefreshToken, now: Instant): String {
        val retiredAt = stored.revokedAt ?: return "expired at ${stored.expiresAt}"
        val replacement = stored.replacedBy ?: return "was revoked at $retiredAt"
        return when {
            replacement.revokedAt != null -> "was rotated at $retiredAt into ${replacement.id}, which has since been used or revoked"
            !retiredAt.plus(properties.refreshReuseWindow).isAfter(now) -> "was rotated at $retiredAt, longer ago than the reuse window"
            else -> "was rotated at $retiredAt and has since expired"
        }
    }

    fun revoke(rawToken: String) {
        repository.findByTokenHash(hash(rawToken)).ifPresent { token ->
            if (token.revokedAt == null) token.revokedAt = Instant.now()
        }
    }

    fun revokeAllForUser(userId: UUID) {
        repository.revokeAllForUser(userId, Instant.now())
    }

    private fun generateRawToken(): String {
        val bytes = ByteArray(TOKEN_BYTES).also(random::nextBytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    /**
     * SHA-256 rather than BCrypt: these are high-entropy random values, so
     * there is nothing to brute-force, and lookup needs a deterministic hash.
     */
    private fun hash(rawToken: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(rawToken.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val TOKEN_BYTES = 32
    }
}
