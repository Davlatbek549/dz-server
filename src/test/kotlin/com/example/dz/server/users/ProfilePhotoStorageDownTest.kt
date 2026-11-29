package com.example.dz.server.users

import com.example.dz.server.common.storage.ImageStorage
import com.example.dz.server.common.storage.StorageUnavailableException
import com.example.dz.server.users.repository.UserRepository
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.UUID
import javax.imageio.ImageIO
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.post
import org.springframework.transaction.annotation.Transactional

/** Storage that is set up but cannot be reached, as when R2 has an outage or the keys are revoked. */
private object DownImageStorage : ImageStorage {
    override val acceptsUploads = true
    override fun put(key: String, bytes: ByteArray, contentType: String): String =
        throw StorageUnavailableException("bucket unreachable", RuntimeException())
    override fun deleteQuietly(url: String) = Unit
}

/** An upload the store refuses is "try again later", the same as storage being switched off — not a 500. */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class ProfilePhotoStorageDownTest {

    @TestConfiguration
    class Config {
        @Bean
        @Primary
        fun downStorage(): ImageStorage = DownImageStorage
    }

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var users: UserRepository

    @Test
    fun `an unreachable store answers PhotosUnavailable and leaves the profile alone`() {
        val email = "user-${UUID.randomUUID()}@example.com"
        val body = mockMvc.post("/api/v1/auth/signup") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"name":"Amelia Hart","email":"$email","password":"correct-horse-battery"}"""
        }.andReturn().response.contentAsString
        users.findByEmailIgnoringCase(email).get().emailVerified = true
        val token = Regex("\"token\":\"([^\"]+)\"").find(body)!!.groupValues[1]

        mockMvc.multipart(HttpMethod.PUT, "/api/v1/users/me/avatar") {
            file(MockMultipartFile("image", "picture.png", MediaType.IMAGE_PNG_VALUE, png(600, 600)))
            header(HttpHeaders.AUTHORIZATION, "Bearer $token")
        }.andExpect {
            status { isEqualTo(503) }
            jsonPath("$.code") { value("PhotosUnavailable") }
        }
        assertNull(users.findByEmailIgnoringCase(email).get().avatarUrl)
    }

    private fun png(width: Int, height: Int): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    }
}
