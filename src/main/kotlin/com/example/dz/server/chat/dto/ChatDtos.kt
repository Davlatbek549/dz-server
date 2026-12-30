package com.example.dz.server.chat.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.time.Instant

data class ChatsResponse(
    val chats: List<ChatResponse>,
)

data class ChatResponse(
    val friend: ChatFriendSummary,
    val lastMessage: MessageResponse?,
    val unreadCount: Int,
)

/** A small duplicate of `friends.dto.FriendSummary` -- each feature owns its own minimal summary shape. */
data class ChatFriendSummary(
    val id: String,
    val name: String,
    val avatarUrl: String?,
)

data class MessagesResponse(
    val messages: List<MessageResponse>,
)

data class MessageResponse(
    val id: String,
    val senderId: String,
    val recipientId: String,
    val text: String,
    val createdAt: Instant,
    val readAt: Instant?,
    /** When the sender last changed the text; null if they never did. */
    val editedAt: Instant?,
)

data class SendMessageRequest(
    @field:NotBlank(message = "Message text is required")
    @field:Size(max = MAX_MESSAGE_LENGTH, message = "Message is too long")
    val text: String,
)

/** Held to the same rules as [SendMessageRequest]: an edit can't say what a new message couldn't. */
data class EditMessageRequest(
    @field:NotBlank(message = "Message text is required")
    @field:Size(max = MAX_MESSAGE_LENGTH, message = "Message is too long")
    val text: String,
)

private const val MAX_MESSAGE_LENGTH = 5000
