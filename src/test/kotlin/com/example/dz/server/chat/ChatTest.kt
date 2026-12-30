package com.example.dz.server.chat

import com.example.dz.server.users.repository.UserRepository
import jakarta.persistence.EntityManager
import java.time.Duration
import java.time.Instant
import java.util.UUID
import org.hamcrest.Matchers.containsString
import org.hamcrest.Matchers.not
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.springframework.transaction.annotation.Transactional

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class ChatTest {

    @Autowired
    private lateinit var mockMvc: MockMvc

    @Autowired
    private lateinit var users: UserRepository

    @Autowired
    private lateinit var entityManager: EntityManager

    private fun signUpAndGetToken(name: String = "Reader"): Pair<UUID, String> {
        val email = "user-${UUID.randomUUID()}@example.com"
        val body = mockMvc.post("/api/v1/auth/signup") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"name":"$name","email":"$email","password":"correct-horse-battery"}"""
        }.andReturn().response.contentAsString
        val user = users.findByEmailIgnoringCase(email).get()
        user.emailVerified = true
        val token = Regex("\"token\":\"([^\"]+)\"").find(body)!!.groupValues[1]
        return user.id!! to token
    }

    /** Alice sends, Bob accepts -- the two are friends by the time this returns. */
    private fun befriend(aliceToken: String, bobToken: String, bobId: UUID) {
        val requestId = requestIdOf(
            mockMvc.post("/api/v1/friends/requests") {
                header(HttpHeaders.AUTHORIZATION, "Bearer $aliceToken")
                contentType = MediaType.APPLICATION_JSON
                content = """{"targetUserId":"$bobId"}"""
            },
        )
        mockMvc.post("/api/v1/friends/requests/$requestId/accept") {
            header(HttpHeaders.AUTHORIZATION, "Bearer $bobToken")
        }.andExpect { status { isOk() } }
    }

    private fun send(token: String, friendId: UUID, text: String) =
        mockMvc.post("/api/v1/messages/$friendId") {
            header(HttpHeaders.AUTHORIZATION, "Bearer $token")
            contentType = MediaType.APPLICATION_JSON
            content = """{"text":"$text"}"""
        }

    private fun mute(token: String, friendId: UUID) =
        mockMvc.patch("/api/v1/friends/$friendId") {
            header(HttpHeaders.AUTHORIZATION, "Bearer $token")
            contentType = MediaType.APPLICATION_JSON
            content = """{"muted":true}"""
        }.andExpect { status { isOk() } }

    private fun edit(token: String, messageId: String, text: String) =
        mockMvc.patch("/api/v1/messages/$messageId") {
            header(HttpHeaders.AUTHORIZATION, "Bearer $token")
            contentType = MediaType.APPLICATION_JSON
            content = """{"text":"$text"}"""
        }

    private fun deleteMessage(token: String, messageId: String) =
        mockMvc.delete("/api/v1/messages/$messageId") { header(HttpHeaders.AUTHORIZATION, "Bearer $token") }

    private fun thread(token: String, friendId: UUID) =
        mockMvc.get("/api/v1/messages/$friendId") { header(HttpHeaders.AUTHORIZATION, "Bearer $token") }

    private fun chats(token: String) =
        mockMvc.get("/api/v1/chats") { header(HttpHeaders.AUTHORIZATION, "Bearer $token") }

    private fun sendAndGetId(token: String, friendId: UUID, text: String): String =
        requestIdOf(send(token, friendId, text).andExpect { status { isCreated() } })

    /** Moves a message into the past. In SQL, because the entity never updates `created_at`. */
    private fun age(messageId: String, by: Duration) {
        entityManager.flush()
        entityManager.createNativeQuery("update messages set created_at = :at where id = :id")
            .setParameter("at", Instant.now().minus(by))
            .setParameter("id", UUID.fromString(messageId))
            .executeUpdate()
        entityManager.clear()
    }

    @Test
    fun `the sender edits a message, and both sides see the new text marked as edited`() {
        val (aliceId, aliceToken) = signUpAndGetToken("Alice")
        val (bobId, bobToken) = signUpAndGetToken("Bob")
        befriend(aliceToken, bobToken, bobId)
        val id = sendAndGetId(aliceToken, bobId, "helo")
        thread(aliceToken, bobId).andExpect { jsonPath("$.messages[0].editedAt") { value(null) } }

        edit(aliceToken, id, "hello").andExpect {
            status { isOk() }
            jsonPath("$.id") { value(id) }
            jsonPath("$.text") { value("hello") }
            jsonPath("$.editedAt") { isNotEmpty() }
        }

        // Read back from the database rather than from what the edit left in memory.
        entityManager.flush()
        entityManager.clear()
        for ((token, friendId) in listOf(aliceToken to bobId, bobToken to aliceId)) {
            thread(token, friendId).andExpect {
                jsonPath("$.messages.length()") { value(1) }
                jsonPath("$.messages[0].text") { value("hello") }
                jsonPath("$.messages[0].editedAt") { isNotEmpty() }
            }
        }
    }

    @Test
    fun `an edit is held to the same rules as sending`() {
        val (_, aliceToken) = signUpAndGetToken("Alice")
        val (bobId, bobToken) = signUpAndGetToken("Bob")
        befriend(aliceToken, bobToken, bobId)
        val id = sendAndGetId(aliceToken, bobId, "original")

        for (text in listOf("   ", "a".repeat(5001))) {
            send(aliceToken, bobId, text).andExpect { status { isBadRequest() } }
            edit(aliceToken, id, text).andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("ValidationFailed") }
            }
        }
        edit(aliceToken, id, "a".repeat(5000)).andExpect { status { isOk() } }
    }

    @Test
    fun `only the sender can edit or delete a message`() {
        val (_, aliceToken) = signUpAndGetToken("Alice")
        val (bobId, bobToken) = signUpAndGetToken("Bob")
        val (_, strangerToken) = signUpAndGetToken("Stranger")
        befriend(aliceToken, bobToken, bobId)
        val id = sendAndGetId(aliceToken, bobId, "mine")

        for (token in listOf(bobToken, strangerToken)) {
            edit(token, id, "not yours").andExpect {
                status { isForbidden() }
                jsonPath("$.code") { value("NotMessageSender") }
            }
            deleteMessage(token, id).andExpect {
                status { isForbidden() }
                jsonPath("$.code") { value("NotMessageSender") }
            }
        }

        thread(aliceToken, bobId).andExpect {
            jsonPath("$.messages[0].text") { value("mine") }
            jsonPath("$.messages[0].editedAt") { value(null) }
        }
    }

    @Test
    fun `a message can be edited for 48 hours, and deleted at any age`() {
        val (_, aliceToken) = signUpAndGetToken("Alice")
        val (bobId, bobToken) = signUpAndGetToken("Bob")
        befriend(aliceToken, bobToken, bobId)
        val id = sendAndGetId(aliceToken, bobId, "original")

        age(id, by = Duration.ofHours(48).minusMinutes(1))
        edit(aliceToken, id, "just in time").andExpect { status { isOk() } }

        age(id, by = Duration.ofHours(48).plusMinutes(1))
        edit(aliceToken, id, "too late").andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("EditWindowExpired") }
        }
        thread(aliceToken, bobId).andExpect { jsonPath("$.messages[0].text") { value("just in time") } }

        deleteMessage(aliceToken, id).andExpect { status { isNoContent() } }
    }

    @Test
    fun `a deleted message disappears from both threads, the unread count and the preview`() {
        val (aliceId, aliceToken) = signUpAndGetToken("Alice")
        val (bobId, bobToken) = signUpAndGetToken("Bob")
        befriend(aliceToken, bobToken, bobId)
        val first = sendAndGetId(aliceToken, bobId, "keep this")
        val second = sendAndGetId(aliceToken, bobId, "not this")
        chats(bobToken).andExpect {
            jsonPath("$.chats[0].lastMessage.text") { value("not this") }
            jsonPath("$.chats[0].unreadCount") { value(2) }
        }

        deleteMessage(aliceToken, second).andExpect { status { isNoContent() } }

        // Chats before threads: opening Bob's thread would mark everything read.
        for (token in listOf(aliceToken, bobToken)) {
            chats(token).andExpect { jsonPath("$.chats[0].lastMessage.text") { value("keep this") } }
        }
        chats(bobToken).andExpect { jsonPath("$.chats[0].unreadCount") { value(1) } }
        for ((token, friendId) in listOf(aliceToken to bobId, bobToken to aliceId)) {
            thread(token, friendId).andExpect {
                jsonPath("$.messages.length()") { value(1) }
                jsonPath("$.messages[0].id") { value(first) }
            }
        }

        // With nothing left, the chat is as empty as before anyone wrote.
        deleteMessage(aliceToken, first).andExpect { status { isNoContent() } }
        chats(bobToken).andExpect {
            jsonPath("$.chats[0].lastMessage") { value(null) }
            jsonPath("$.chats[0].unreadCount") { value(0) }
        }
    }

    @Test
    fun `a deleted message can't be deleted again or edited, and neither can one that never was`() {
        val (_, aliceToken) = signUpAndGetToken("Alice")
        val (bobId, bobToken) = signUpAndGetToken("Bob")
        befriend(aliceToken, bobToken, bobId)
        val id = sendAndGetId(aliceToken, bobId, "gone")
        deleteMessage(aliceToken, id).andExpect { status { isNoContent() } }

        for (missing in listOf(id, UUID.randomUUID().toString())) {
            deleteMessage(aliceToken, missing).andExpect {
                status { isNotFound() }
                jsonPath("$.code") { value("MessageNotFound") }
            }
            edit(aliceToken, missing, "back again").andExpect { status { isNotFound() } }
        }
        // Not even the 403 a live message would give away.
        deleteMessage(bobToken, id).andExpect { status { isNotFound() } }
    }

    @Test
    fun `a message from a muted friend is delivered but not notified`() {
        val (aliceId, aliceToken) = signUpAndGetToken("Alice")
        val (bobId, bobToken) = signUpAndGetToken("Bob")
        befriend(aliceToken, bobToken, bobId)
        mute(bobToken, aliceId)

        send(aliceToken, bobId, "you won't hear about this").andExpect { status { isCreated() } }

        mockMvc.get("/api/v1/notifications") { header(HttpHeaders.AUTHORIZATION, "Bearer $bobToken") }
            .andExpect { jsonPath("$.notifications[?(@.category=='Chat')]") { isEmpty() } }
        // Muted, not blocked: the message still arrives and counts as unread.
        mockMvc.get("/api/v1/chats") { header(HttpHeaders.AUTHORIZATION, "Bearer $bobToken") }
            .andExpect { jsonPath("$.chats[0].unreadCount") { value(1) } }

        // The mute is Bob's alone -- Alice still hears from him.
        send(bobToken, aliceId, "but I can still reach you").andExpect { status { isCreated() } }
        mockMvc.get("/api/v1/notifications") { header(HttpHeaders.AUTHORIZATION, "Bearer $aliceToken") }
            .andExpect { jsonPath("$.notifications[?(@.category=='Chat')].title") { value("New message from Bob") } }
    }

    @Test
    fun `a message is notified by who sent it, without its text`() {
        val (aliceId, aliceToken) = signUpAndGetToken("Alice")
        val (bobId, bobToken) = signUpAndGetToken("Bob")
        befriend(aliceToken, bobToken, bobId)

        send(aliceToken, bobId, "ping").andExpect { status { isCreated() } }

        mockMvc.get("/api/v1/notifications") { header(HttpHeaders.AUTHORIZATION, "Bearer $bobToken") }
            .andExpect {
                jsonPath("$.notifications[?(@.category=='Chat')].title") { value("New message from Alice") }
                jsonPath("$.notifications[?(@.category=='Chat')].message") { value("") }
                jsonPath("$.notifications[?(@.category=='Chat')].senderId") { value(aliceId.toString()) }
                // The friend request that came first is not a chat, so it names nobody.
                jsonPath("$.notifications[?(@.category=='Friends')].senderId") { value(null) }
                // Nowhere else in the feed either: a copy would outlive an edit or a delete.
                content { string(not(containsString("ping"))) }
            }
    }

    @Test
    fun `deleting a friend hides the thread, and becoming friends again brings it back`() {
        val (aliceId, aliceToken) = signUpAndGetToken("Alice")
        val (bobId, bobToken) = signUpAndGetToken("Bob")
        befriend(aliceToken, bobToken, bobId)
        send(aliceToken, bobId, "before the falling-out").andExpect { status { isCreated() } }

        mockMvc.delete("/api/v1/friends/$bobId") { header(HttpHeaders.AUTHORIZATION, "Bearer $aliceToken") }
            .andExpect { status { isNoContent() } }

        mockMvc.get("/api/v1/messages/$aliceId") { header(HttpHeaders.AUTHORIZATION, "Bearer $bobToken") }
            .andExpect { status { isNotFound() } }
        send(bobToken, aliceId, "hello?").andExpect { status { isNotFound() } }
        mockMvc.get("/api/v1/chats") { header(HttpHeaders.AUTHORIZATION, "Bearer $bobToken") }
            .andExpect { jsonPath("$.chats.length()") { value(0) } }

        befriend(aliceToken, bobToken, bobId)

        mockMvc.get("/api/v1/messages/$aliceId") { header(HttpHeaders.AUTHORIZATION, "Bearer $bobToken") }
            .andExpect {
                status { isOk() }
                jsonPath("$.messages.length()") { value(1) }
                jsonPath("$.messages[0].text") { value("before the falling-out") }
            }
    }

    private fun requestIdOf(result: ResultActionsDsl): String {
        val body = result.andReturn().response.contentAsString
        return Regex("\"id\":\"([^\"]+)\"").find(body)!!.groupValues[1]
    }

    @Test
    fun `chats and messages require authentication`() {
        mockMvc.get("/api/v1/chats").andExpect { status { isUnauthorized() } }
        mockMvc.get("/api/v1/messages/${UUID.randomUUID()}").andExpect { status { isUnauthorized() } }
        mockMvc.post("/api/v1/messages/${UUID.randomUUID()}") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"text":"hi"}"""
        }.andExpect { status { isUnauthorized() } }
        mockMvc.patch("/api/v1/messages/${UUID.randomUUID()}") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"text":"hi"}"""
        }.andExpect { status { isUnauthorized() } }
        mockMvc.delete("/api/v1/messages/${UUID.randomUUID()}").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `a fresh friendship has no messages and an empty-preview chat entry`() {
        val (_, aliceToken) = signUpAndGetToken("Alice")
        val (bobId, bobToken) = signUpAndGetToken("Bob")
        befriend(aliceToken, bobToken, bobId)

        mockMvc.get("/api/v1/chats") { header(HttpHeaders.AUTHORIZATION, "Bearer $aliceToken") }
            .andExpect {
                status { isOk() }
                jsonPath("$.chats.length()") { value(1) }
                jsonPath("$.chats[0].friend.id") { value(bobId.toString()) }
                jsonPath("$.chats[0].unreadCount") { value(0) }
            }
        mockMvc.get("/api/v1/messages/$bobId") { header(HttpHeaders.AUTHORIZATION, "Bearer $aliceToken") }
            .andExpect { jsonPath("$.messages.length()") { value(0) } }
    }

    @Test
    fun `a message sent between friends is visible to both, and tracked as unread until read`() {
        val (aliceId, aliceToken) = signUpAndGetToken("Alice")
        val (bobId, bobToken) = signUpAndGetToken("Bob")
        befriend(aliceToken, bobToken, bobId)

        send(aliceToken, bobId, "hello bob").andExpect {
            status { isCreated() }
            jsonPath("$.senderId") { value(aliceId.toString()) }
            jsonPath("$.text") { value("hello bob") }
        }

        // Before anyone opens the thread: Bob has one unread message, Alice (the sender) has none.
        mockMvc.get("/api/v1/chats") { header(HttpHeaders.AUTHORIZATION, "Bearer $bobToken") }
            .andExpect {
                jsonPath("$.chats[0].lastMessage.text") { value("hello bob") }
                jsonPath("$.chats[0].unreadCount") { value(1) }
            }
        mockMvc.get("/api/v1/chats") { header(HttpHeaders.AUTHORIZATION, "Bearer $aliceToken") }
            .andExpect { jsonPath("$.chats[0].unreadCount") { value(0) } }

        // Opening the thread, from either side, is visible -- and marks Bob's copy read.
        mockMvc.get("/api/v1/messages/$aliceId") { header(HttpHeaders.AUTHORIZATION, "Bearer $bobToken") }
            .andExpect {
                status { isOk() }
                jsonPath("$.messages.length()") { value(1) }
                jsonPath("$.messages[0].text") { value("hello bob") }
            }
        mockMvc.get("/api/v1/messages/$bobId") { header(HttpHeaders.AUTHORIZATION, "Bearer $aliceToken") }
            .andExpect { jsonPath("$.messages.length()") { value(1) } }

        mockMvc.get("/api/v1/chats") { header(HttpHeaders.AUTHORIZATION, "Bearer $bobToken") }
            .andExpect { jsonPath("$.chats[0].unreadCount") { value(0) } }
    }

    @Test
    fun `a non-friend cannot send or read messages`() {
        val (_, aliceToken) = signUpAndGetToken("Alice")
        val (bobId, _) = signUpAndGetToken("Bob")

        send(aliceToken, bobId, "hi").andExpect {
            status { isNotFound() }
            jsonPath("$.code") { value("FriendNotFound") }
        }
        mockMvc.get("/api/v1/messages/$bobId") { header(HttpHeaders.AUTHORIZATION, "Bearer $aliceToken") }
            .andExpect { status { isNotFound() } }
    }
}
