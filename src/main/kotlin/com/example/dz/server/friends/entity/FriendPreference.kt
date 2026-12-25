package com.example.dz.server.friends.entity

import jakarta.persistence.Column
import jakarta.persistence.Embeddable
import jakarta.persistence.EmbeddedId
import jakarta.persistence.Entity
import jakarta.persistence.Table
import java.io.Serializable
import java.time.Instant
import java.util.UUID

/** [userId]'s side only -- the same pair the other way round is the friend's own, separate row. */
@Embeddable
data class FriendPreferenceId(
    @Column(name = "user_id", nullable = false, updatable = false)
    var userId: UUID,

    @Column(name = "friend_id", nullable = false, updatable = false)
    var friendId: UUID,
) : Serializable

/**
 * One user's private settings for one friend. Written only through
 * `FriendPreferenceRepository.upsert`, so this entity is read-only in
 * practice. See `V14__create_friend_preferences_table.sql`.
 */
@Entity
@Table(name = "friend_preferences")
class FriendPreference(

    @EmbeddedId
    var id: FriendPreferenceId,

    @Column(nullable = false)
    var muted: Boolean = false,

    @Column(nullable = false)
    var archived: Boolean = false,
) {
    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now()
}
