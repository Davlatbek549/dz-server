package com.example.dz.server.users.service

import com.example.dz.server.friends.entity.FriendRequestStatus
import com.example.dz.server.friends.repository.FriendRequestRepository
import com.example.dz.server.library.entity.LibraryBook
import com.example.dz.server.library.repository.LibraryBookRepository
import com.example.dz.server.users.dto.PublicProfileResponse
import com.example.dz.server.users.dto.Relationship
import com.example.dz.server.users.dto.ShelfBook
import com.example.dz.server.users.entity.ProfileVisibility
import com.example.dz.server.users.entity.User
import com.example.dz.server.users.exception.ProfileNotFoundException
import com.example.dz.server.users.repository.UserRepository
import java.util.UUID
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Decides what one reader may see of another's profile: the one place `profile_visibility` is
 * enforced. See [PublicProfileResponse] for what each answer carries.
 */
@Service
@Transactional(readOnly = true)
class PublicProfileService(
    private val users: UserRepository,
    private val friendRequests: FriendRequestRepository,
    private val libraryBooks: LibraryBookRepository,
) {

    fun profileOf(viewerId: UUID, rawProfileId: String): PublicProfileResponse {
        // Parsed here rather than bound as a UUID: a malformed id is simply a profile that does
        // not exist, not a 400 that would tell the caller something about the id's shape.
        val profileId = runCatching { UUID.fromString(rawProfileId) }.getOrNull()
            ?: throw ProfileNotFoundException()
        val user = users.findById(profileId).orElse(null)
            ?.takeIf { it.enabled }
            ?: throw ProfileNotFoundException()

        val relationship = relationshipBetween(viewerId, profileId)
        val restricted = user.profileVisibility == ProfileVisibility.PRIVATE &&
            relationship != Relationship.Self && relationship != Relationship.Friend

        return if (restricted) restrictedView(user, relationship) else fullView(user, relationship)
    }

    private fun relationshipBetween(viewerId: UUID, profileId: UUID): Relationship {
        if (viewerId == profileId) return Relationship.Self
        if (friendRequests.findBetween(viewerId, profileId, FriendRequestStatus.Accepted).isPresent) {
            return Relationship.Friend
        }
        val pending = friendRequests.findBetween(viewerId, profileId, FriendRequestStatus.Pending).orElse(null)
            ?: return Relationship.None
        return if (pending.requesterId == viewerId) Relationship.RequestSent else Relationship.RequestReceived
    }

    private fun fullView(user: User, relationship: Relationship): PublicProfileResponse {
        val userId = user.requireId()
        val library = libraryBooks.findAllByUserIdOrderByAddedAtDesc(userId)
        return PublicProfileResponse(
            id = userId.toString(),
            name = user.name,
            username = user.username,
            avatarUrl = user.avatarUrl,
            visibility = user.profileVisibility,
            relationship = relationship,
            restricted = false,
            bannerUrl = user.bannerUrl,
            bio = user.bio,
            specialityKind = user.specialityKind,
            speciality = user.speciality,
            bookCount = library.size,
            friendCount = friendRequests.findAllForUser(userId, FriendRequestStatus.Accepted).size,
            currentBook = libraryBooks.findContinueReading(userId, PageRequest.of(0, 1)).firstOrNull()?.toShelfBook(),
            shelf = library.take(PublicProfileResponse.SHELF_LIMIT).map { it.toShelfBook() },
        )
    }

    private fun restrictedView(user: User, relationship: Relationship) = PublicProfileResponse(
        id = user.requireId().toString(),
        name = user.name,
        username = user.username,
        avatarUrl = user.avatarUrl,
        visibility = user.profileVisibility,
        relationship = relationship,
        restricted = true,
        bannerUrl = null,
        bio = null,
        specialityKind = null,
        speciality = null,
        bookCount = null,
        friendCount = null,
        currentBook = null,
        shelf = emptyList(),
    )

    private fun LibraryBook.toShelfBook() = ShelfBook(
        bookId = bookId,
        title = title,
        author = author,
        coverUrl = coverUrl,
        progressPercent = progressPercent,
    )
}
