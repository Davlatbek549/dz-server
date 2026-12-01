package com.example.dz.server.users.dto

import com.example.dz.server.users.entity.ProfileVisibility
import com.example.dz.server.users.entity.SpecialityKind

/**
 * Someone's profile as another reader sees it, from `GET /users/{id}`.
 *
 * What it carries depends on [visibility] and [relationship]. An open profile, a friend's profile
 * and your own are [restricted] = false and carry everything below. A private profile seen by
 * anyone who is not an accepted friend is [restricted] = true: only who it is — [name],
 * [username], [avatarUrl] — so they can still recognise the person and send a request, and every
 * other field is null or empty.
 *
 * Never here, whatever the relationship: email, phone, address, date of birth and gender. Edit
 * Profile marks those "only you see these", and no other reader is ever sent them.
 */
data class PublicProfileResponse(
    val id: String,
    val name: String,
    val username: String?,
    val avatarUrl: String?,
    val visibility: ProfileVisibility,
    val relationship: Relationship,
    val restricted: Boolean,
    val bannerUrl: String?,
    val bio: String?,
    val specialityKind: SpecialityKind?,
    val speciality: String?,
    /** Books in their library. Null when [restricted]. */
    val bookCount: Int?,
    /** Accepted friends. Null when [restricted]. */
    val friendCount: Int?,
    /** What they are reading now, the book they opened most recently. */
    val currentBook: ShelfBook?,
    /** Their most recently added books, newest first, at most [SHELF_LIMIT]. */
    val shelf: List<ShelfBook>,
) {
    companion object {
        const val SHELF_LIMIT = 20
    }
}

/** How the caller stands with the person whose profile this is. */
enum class Relationship {
    /** The caller's own profile. */
    Self,
    Friend,

    /** The caller asked; the other person has not answered yet. */
    RequestSent,

    /** The other person asked the caller; the caller has not answered yet. */
    RequestReceived,
    None,
}

/**
 * A book on someone's shelf: what a reader needs to recognise it. The library's text address and
 * notes stay with its owner.
 */
data class ShelfBook(
    val bookId: String,
    val title: String,
    val author: String?,
    val coverUrl: String?,
    val progressPercent: Int,
)
