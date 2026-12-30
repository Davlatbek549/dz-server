package com.example.dz.server.chat.service

import com.example.dz.server.chat.dto.ChatResponse
import com.example.dz.server.chat.dto.ChatsResponse
import com.example.dz.server.chat.dto.MessageResponse
import com.example.dz.server.chat.dto.MessagesResponse
import com.example.dz.server.chat.entity.Message
import com.example.dz.server.chat.exception.MessageErrorCode
import com.example.dz.server.chat.exception.MessageException
import com.example.dz.server.chat.exception.MessageNotFoundException
import com.example.dz.server.chat.mapper.toChatFriendSummary
import com.example.dz.server.chat.mapper.toResponse
import com.example.dz.server.chat.repository.MessageRepository
import com.example.dz.server.friends.entity.FriendRequestStatus
import com.example.dz.server.friends.exception.FriendNotFoundException
import com.example.dz.server.friends.repository.FriendPreferenceRepository
import com.example.dz.server.friends.repository.FriendRequestRepository
import com.example.dz.server.notifications.entity.NotificationCategory
import com.example.dz.server.notifications.service.NotificationService
import com.example.dz.server.users.exception.UserNotFoundException
import com.example.dz.server.users.repository.UserRepository
import java.time.Duration
import java.time.Instant
import java.util.UUID
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
@Transactional
class ChatService(
    private val messages: MessageRepository,
    private val friendRequests: FriendRequestRepository,
    private val friendPreferences: FriendPreferenceRepository,
    private val users: UserRepository,
    private val notificationService: NotificationService,
) {

    @Transactional(readOnly = true)
    fun listChats(userId: UUID): ChatsResponse {
        val friendIds = friendRequests.findAllForUser(userId, FriendRequestStatus.Accepted)
            .map { if (it.requesterId == userId) it.addresseeId else it.requesterId }
        val friendsById = users.findAllById(friendIds).associateBy { it.requireId() }

        val chats = friendIds.mapNotNull { friendId ->
            val friend = friendsById[friendId] ?: return@mapNotNull null
            val lastMessage = messages.findThreadDesc(userId, friendId, PageRequest.of(0, 1)).firstOrNull()
            val unread = messages.countBySenderIdAndRecipientIdAndReadAtIsNullAndDeletedAtIsNull(friendId, userId)
            ChatResponse(
                friend = friend.toChatFriendSummary(),
                lastMessage = lastMessage?.toResponse(),
                unreadCount = unread.toInt(),
            )
        }
        return ChatsResponse(chats = chats)
    }

    /**
     * Not read-only: opening a thread marks the friend's messages, and the
     * notifications about them, read as a side effect, which Postgres refuses
     * inside a read-only transaction.
     */
    fun getMessages(userId: UUID, friendId: UUID): MessagesResponse {
        requireFriendship(userId, friendId)
        // Marked read before the fetch, so the response reflects the state it just set.
        messages.markThreadRead(userId, friendId, Instant.now())
        // Also before the fetch, and it has to be. A message and its notification are committed
        // together, so any notification marked here has its message in the thread returned below.
        // Marked after the fetch, one arriving in between would be read without being shown.
        notificationService.markChatRead(userId = userId, senderId = friendId)
        val thread = messages.findThread(userId, friendId)
        return MessagesResponse(messages = thread.map { it.toResponse() })
    }

    fun sendMessage(userId: UUID, friendId: UUID, text: String): MessageResponse {
        requireFriendship(userId, friendId)
        val sender = users.findById(userId).orElseThrow { UserNotFoundException(userId) }
        val message = messages.save(Message(senderId = userId, recipientId = friendId, text = text))

        // The recipient muted the sender: the message is still delivered and
        // counts as unread, it just doesn't land in their notification feed.
        // Chat is the only place a friend's own doing notifies anyone today; if
        // friend-activity notifications are ever added (a friend finished a
        // book, started a new one), mute will need applying there too.
        if (!friendPreferences.isMuted(userId = friendId, friendId = userId)) {
            notificationService.notify(
                userId = friendId,
                category = NotificationCategory.Chat,
                title = "New message from ${sender.name}",
                // Never the text: a copy here would outlive an edit or a delete.
                message = "",
                senderId = userId,
            )
        }

        return message.toResponse()
    }

    fun editMessage(userId: UUID, messageId: UUID, text: String): MessageResponse {
        val message = requireOwnMessage(userId, messageId)
        val now = Instant.now()
        if (now.isAfter(message.createdAt.plus(EDIT_WINDOW))) {
            throw MessageException(MessageErrorCode.EditWindowExpired, "This message is too old to edit")
        }
        message.text = text
        message.editedAt = now
        return message.toResponse()
    }

    /** Unlike an edit, allowed however old the message is. */
    fun deleteMessage(userId: UUID, messageId: UUID) {
        requireOwnMessage(userId, messageId).deletedAt = Instant.now()
    }

    /** A deleted message is not found for anyone, its sender included. */
    private fun requireOwnMessage(userId: UUID, messageId: UUID): Message {
        val message = messages.findForUpdate(messageId) ?: throw MessageNotFoundException(messageId.toString())
        if (message.senderId != userId) {
            throw MessageException(MessageErrorCode.NotMessageSender, "Only the sender can change a message")
        }
        return message
    }

    private fun requireFriendship(userId: UUID, friendId: UUID) {
        friendRequests.findBetween(userId, friendId, FriendRequestStatus.Accepted)
            .orElseThrow { FriendNotFoundException(friendId.toString()) }
    }

    private companion object {
        /** How long after sending a message its text can still be changed. */
        val EDIT_WINDOW: Duration = Duration.ofHours(48)
    }
}
