package com.example.dz.server.users

import com.example.dz.server.users.entity.ProfileVisibility
import com.example.dz.server.users.repository.UserRepository
import java.util.UUID
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.springframework.transaction.annotation.Transactional

/**
 * `GET /users/{id}`: what one reader may see of another. Open shows everything a profile has; a
 * private profile shows only who it is until the viewer is an accepted friend. The fields Edit
 * Profile keeps to its owner are never sent to anyone.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class PublicProfileTest {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository

    private class Reader(val id: UUID, val token: String)

    private fun reader(name: String, visibility: ProfileVisibility = ProfileVisibility.OPEN): Reader {
        val email = "user-${UUID.randomUUID()}@example.com"
        val body = mockMvc.post("/api/v1/auth/signup") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"name":"$name","email":"$email","password":"correct-horse-battery"}"""
        }.andReturn().response.contentAsString
        val user = users.findByEmailIgnoringCase(email).get().apply {
            emailVerified = true
            profileVisibility = visibility
            username = "${name.lowercase()}_${UUID.randomUUID().toString().take(6)}"
            bio = "Slow mornings, long novels"
            bannerUrl = "https://photos.example.com/banners/b.jpg"
            avatarUrl = "https://photos.example.com/avatars/a.jpg"
            speciality = "Editor"
            phoneNumber = "7700 900123"
            phoneCountry = "GB"
            addressCity = "London"
        }
        return Reader(user.requireId(), Regex("\"token\":\"([^\"]+)\"").find(body)!!.groupValues[1])
    }

    private fun Reader.addsBook(bookId: String, title: String) {
        mockMvc.put("/api/v1/library/books/$bookId") {
            header(HttpHeaders.AUTHORIZATION, "Bearer $token")
            contentType = MediaType.APPLICATION_JSON
            content = """{"title":"$title","author":"Jane Austen","progressPercent":40}"""
        }.andExpect { status { isOk() } }
    }

    private fun Reader.asks(other: Reader): String {
        val body = mockMvc.post("/api/v1/friends/requests") {
            header(HttpHeaders.AUTHORIZATION, "Bearer $token")
            contentType = MediaType.APPLICATION_JSON
            content = """{"targetUserId":"${other.id}"}"""
        }.andReturn().response.contentAsString
        return Regex("\"id\":\"([^\"]+)\"").find(body)!!.groupValues[1]
    }

    private fun Reader.accepts(requestId: String) {
        mockMvc.post("/api/v1/friends/requests/$requestId/accept") {
            header(HttpHeaders.AUTHORIZATION, "Bearer $token")
        }.andExpect { status { isOk() } }
    }

    private fun Reader.views(profileId: Any): ResultActionsDsl =
        mockMvc.get("/api/v1/users/$profileId") { header(HttpHeaders.AUTHORIZATION, "Bearer $token") }

    /** The owner-only fields from Edit Profile, which no other reader is ever sent. */
    private fun ResultActionsDsl.withoutPrivateFields() = andExpect {
        jsonPath("$.email") { doesNotExist() }
        jsonPath("$.phoneNumber") { doesNotExist() }
        jsonPath("$.phoneCountry") { doesNotExist() }
        jsonPath("$.address") { doesNotExist() }
        jsonPath("$.dateOfBirth") { doesNotExist() }
        jsonPath("$.gender") { doesNotExist() }
    }

    @Test
    fun `an open profile shows everything it has to anyone signed in`() {
        val amelia = reader("Amelia")
        amelia.addsBook("pride", "Pride and Prejudice")
        val stranger = reader("Stranger")

        stranger.views(amelia.id).andExpect {
            status { isOk() }
            jsonPath("$.name") { value("Amelia") }
            jsonPath("$.relationship") { value("None") }
            jsonPath("$.restricted") { value(false) }
            jsonPath("$.bio") { value("Slow mornings, long novels") }
            jsonPath("$.bannerUrl") { value("https://photos.example.com/banners/b.jpg") }
            jsonPath("$.speciality") { value("Editor") }
            jsonPath("$.bookCount") { value(1) }
            jsonPath("$.friendCount") { value(0) }
            jsonPath("$.shelf[0].title") { value("Pride and Prejudice") }
            jsonPath("$.shelf[0].textUrl") { doesNotExist() }
        }.withoutPrivateFields()
    }

    @Test
    fun `a private profile shows a stranger only who it is`() {
        val amelia = reader("Amelia", ProfileVisibility.PRIVATE)
        amelia.addsBook("pride", "Pride and Prejudice")
        val stranger = reader("Stranger")

        stranger.views(amelia.id).andExpect {
            status { isOk() }
            jsonPath("$.name") { value("Amelia") }
            jsonPath("$.username") { exists() }
            jsonPath("$.avatarUrl") { value("https://photos.example.com/avatars/a.jpg") }
            jsonPath("$.visibility") { value("PRIVATE") }
            jsonPath("$.restricted") { value(true) }
            jsonPath("$.bio") { value(null) }
            jsonPath("$.bannerUrl") { value(null) }
            jsonPath("$.speciality") { value(null) }
            jsonPath("$.bookCount") { value(null) }
            jsonPath("$.friendCount") { value(null) }
            jsonPath("$.currentBook") { value(null) }
            jsonPath("$.shelf.length()") { value(0) }
        }.withoutPrivateFields()
    }

    @Test
    fun `a pending request is not enough, either way round`() {
        val amelia = reader("Amelia", ProfileVisibility.PRIVATE)
        val asker = reader("Asker")
        val asked = reader("Asked")
        asker.asks(amelia)
        amelia.asks(asked)

        asker.views(amelia.id).andExpect {
            jsonPath("$.relationship") { value("RequestSent") }
            jsonPath("$.restricted") { value(true) }
        }
        asked.views(amelia.id).andExpect {
            jsonPath("$.relationship") { value("RequestReceived") }
            jsonPath("$.restricted") { value(true) }
        }
    }

    @Test
    fun `an accepted friend sees a private profile in full`() {
        val amelia = reader("Amelia", ProfileVisibility.PRIVATE)
        amelia.addsBook("pride", "Pride and Prejudice")
        val friend = reader("Friend")
        amelia.accepts(friend.asks(amelia))

        friend.views(amelia.id).andExpect {
            status { isOk() }
            jsonPath("$.relationship") { value("Friend") }
            jsonPath("$.restricted") { value(false) }
            jsonPath("$.bio") { value("Slow mornings, long novels") }
            jsonPath("$.friendCount") { value(1) }
            jsonPath("$.currentBook.title") { value("Pride and Prejudice") }
        }.withoutPrivateFields()
    }

    @Test
    fun `your own private profile is never restricted to you`() {
        val amelia = reader("Amelia", ProfileVisibility.PRIVATE)

        amelia.views(amelia.id).andExpect {
            jsonPath("$.relationship") { value("Self") }
            jsonPath("$.restricted") { value(false) }
            jsonPath("$.bio") { value("Slow mornings, long novels") }
        }.withoutPrivateFields()
    }

    @Test
    fun `switching to private takes effect on the next look`() {
        val amelia = reader("Amelia")
        val stranger = reader("Stranger")
        stranger.views(amelia.id).andExpect { jsonPath("$.restricted") { value(false) } }

        users.findById(amelia.id).get().profileVisibility = ProfileVisibility.PRIVATE

        stranger.views(amelia.id).andExpect { jsonPath("$.restricted") { value(true) } }
    }

    @Test
    fun `missing, malformed and disabled ids are all just not found`() {
        val viewer = reader("Viewer")
        val disabled = reader("Gone")
        users.findById(disabled.id).get().enabled = false

        for (id in listOf(UUID.randomUUID().toString(), "not-a-uuid", disabled.id.toString())) {
            viewer.views(id).andExpect {
                status { isNotFound() }
                jsonPath("$.code") { value("ProfileNotFound") }
            }
        }
    }

    @Test
    fun `me and the username check still reach their own endpoints`() {
        val viewer = reader("Viewer")

        viewer.views("me").andExpect { jsonPath("$.user.email") { exists() } }
        mockMvc.get("/api/v1/users/username-availability") {
            header(HttpHeaders.AUTHORIZATION, "Bearer ${viewer.token}")
            param("username", "someone_new")
        }.andExpect { jsonPath("$.available") { value(true) } }
    }

    @Test
    fun `profiles need a signed-in, verified reader`() {
        val amelia = reader("Amelia")
        mockMvc.get("/api/v1/users/${amelia.id}").andExpect { status { isUnauthorized() } }

        val unverified = reader("Unverified")
        users.findById(unverified.id).get().emailVerified = false
        unverified.views(amelia.id).andExpect { jsonPath("$.code") { value("EmailNotVerified") } }
    }
}
