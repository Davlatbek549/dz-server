package com.example.dz.server.common.storage

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import software.amazon.awssdk.core.exception.SdkClientException
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest
import software.amazon.awssdk.services.s3.model.DeleteObjectResponse
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.PutObjectResponse

private const val PUBLIC = "https://photos.example.com"

/** Stand-in for the bucket: records what was asked of it, or fails when told to. */
private class FakeS3(private val failing: Boolean = false) : S3Client {
    val puts = mutableListOf<Pair<PutObjectRequest, ByteArray>>()
    val deletes = mutableListOf<DeleteObjectRequest>()

    override fun putObject(request: PutObjectRequest, body: RequestBody): PutObjectResponse {
        if (failing) throw SdkClientException.create("bucket unreachable")
        puts += request to body.contentStreamProvider().newStream().readAllBytes()
        return PutObjectResponse.builder().build()
    }

    override fun deleteObject(request: DeleteObjectRequest): DeleteObjectResponse {
        if (failing) throw SdkClientException.create("bucket unreachable")
        deletes += request
        return DeleteObjectResponse.builder().build()
    }

    override fun serviceName(): String = "s3"
    override fun close() = Unit
}

class S3ImageStorageTest {

    private val complete = S3Properties(
        endpoint = "https://account.r2.cloudflarestorage.com",
        bucket = "dz-photos",
        accessKeyId = "id",
        secretAccessKey = "secret",
    )

    @Test
    fun `put stores the bytes under the key and answers with the public address`() {
        val s3 = FakeS3()
        val storage = S3ImageStorage(s3, "dz-photos", PUBLIC)

        val url = storage.put("avatars/a.jpg", byteArrayOf(1, 2, 3), "image/jpeg")

        assertEquals("$PUBLIC/avatars/a.jpg", url)
        val (request, bytes) = s3.puts.single()
        assertEquals("dz-photos", request.bucket())
        assertEquals("avatars/a.jpg", request.key())
        assertEquals("image/jpeg", request.contentType())
        assertEquals("public, max-age=31536000, immutable", request.cacheControl())
        assertEquals(listOf<Byte>(1, 2, 3), bytes.toList())
    }

    @Test
    fun `a bucket that cannot be reached makes put say storage is unavailable`() {
        val storage = S3ImageStorage(FakeS3(failing = true), "dz-photos", PUBLIC)

        assertThrows<StorageUnavailableException> { storage.put("avatars/a.jpg", byteArrayOf(1), "image/jpeg") }
    }

    @Test
    fun `deleteQuietly removes our own files by key`() {
        val s3 = FakeS3()
        S3ImageStorage(s3, "dz-photos", PUBLIC).deleteQuietly("$PUBLIC/banners/b.jpg")

        val request = s3.deletes.single()
        assertEquals("dz-photos", request.bucket())
        assertEquals("banners/b.jpg", request.key())
    }

    @Test
    fun `deleteQuietly leaves addresses from elsewhere alone`() {
        val s3 = FakeS3()
        S3ImageStorage(s3, "dz-photos", PUBLIC).deleteQuietly("https://lh3.googleusercontent.com/a/photo")

        assertTrue(s3.deletes.isEmpty())
    }

    @Test
    fun `deleteQuietly never throws`() {
        S3ImageStorage(FakeS3(failing = true), "dz-photos", PUBLIC).deleteQuietly("$PUBLIC/avatars/a.jpg")
    }

    @Test
    fun `a complete configuration builds a client`() {
        assertTrue(S3ImageStorage.create(complete, "$PUBLIC/").acceptsUploads)
    }

    @Test
    fun `missing settings stop startup and are named`() {
        val failure = assertThrows<IllegalArgumentException> {
            S3ImageStorage.requireComplete(complete.copy(bucket = "", secretAccessKey = " "), PUBLIC)
        }
        assertTrue("DZ_S3_BUCKET" in failure.message!!)
        assertTrue("DZ_S3_SECRET_ACCESS_KEY" in failure.message!!)
        assertTrue("DZ_S3_ENDPOINT" !in failure.message!!)
    }

    @Test
    fun `the development public address is refused`() {
        assertThrows<IllegalArgumentException> {
            S3ImageStorage.requireComplete(complete, "http://localhost:8080/files")
        }
        assertThrows<IllegalArgumentException> {
            S3ImageStorage.requireComplete(complete, "http://photos.example.com")
        }
    }
}
