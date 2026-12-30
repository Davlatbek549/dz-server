package com.example.dz.server.notifications.repository

import com.example.dz.server.notifications.entity.Notification
import com.example.dz.server.notifications.entity.NotificationCategory
import java.util.Optional
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query

/**
 * Every lookup takes a `userId`, so another user's notification id resolves
 * to nothing here -- same guarantee as [com.example.dz.server.library.repository.LibraryBookRepository].
 */
interface NotificationRepository : JpaRepository<Notification, UUID> {

    fun findAllByUserIdOrderByCreatedAtDesc(userId: UUID): List<Notification>

    fun findByIdAndUserId(id: UUID, userId: UUID): Optional<Notification>

    /** Rows with no sender, from before it was recorded, never match and stay as they are. */
    @Modifying
    @Query(
        """
        update Notification n set n.isRead = true
         where n.userId = :userId and n.senderId = :senderId and n.category = :category and n.isRead = false
        """,
    )
    fun markReadFromSender(userId: UUID, senderId: UUID, category: NotificationCategory): Int
}
