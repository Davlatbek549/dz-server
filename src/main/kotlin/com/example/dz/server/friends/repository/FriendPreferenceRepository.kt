package com.example.dz.server.friends.repository

import com.example.dz.server.friends.entity.FriendPreference
import com.example.dz.server.friends.entity.FriendPreferenceId
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query

interface FriendPreferenceRepository : JpaRepository<FriendPreference, FriendPreferenceId> {

    /** Everything this user has set, for every friend -- joined onto the friends list in memory. */
    @Query("select p from FriendPreference p where p.id.userId = :userId")
    fun findAllForUser(userId: UUID): List<FriendPreference>

    /**
     * Creates the row on first use or changes it in place, in one statement, so
     * two first-time writes for the same pair can't race into a primary-key
     * violation. A null flag keeps its current value -- or the column default
     * on insert -- which is what makes the PATCH partial. The casts give
     * Postgres a type for a null parameter, which it can't infer on its own.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        value = """
        insert into friend_preferences (user_id, friend_id, muted, archived)
        values (:userId, :friendId,
                coalesce(cast(:muted as boolean), false),
                coalesce(cast(:archived as boolean), false))
        on conflict (user_id, friend_id) do update
           set muted      = coalesce(cast(:muted as boolean), friend_preferences.muted),
               archived   = coalesce(cast(:archived as boolean), friend_preferences.archived),
               updated_at = now()
        """,
        nativeQuery = true,
    )
    fun upsert(userId: UUID, friendId: UUID, muted: Boolean?, archived: Boolean?): Int

    /** Whether [userId] has muted [friendId] -- checked before notifying [userId] about them. */
    @Query(
        """
        select count(p) > 0 from FriendPreference p
         where p.id.userId = :userId and p.id.friendId = :friendId and p.muted = true
        """,
    )
    fun isMuted(userId: UUID, friendId: UUID): Boolean

    /** Both people's rows for the pair -- ending a friendship clears each side's view of the other. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        """
        delete from FriendPreference p
         where (p.id.userId = :userId and p.id.friendId = :friendId)
            or (p.id.userId = :friendId and p.id.friendId = :userId)
        """,
    )
    fun deleteBetween(userId: UUID, friendId: UUID): Int
}
