package com.example.dz.server.common.storage

import java.net.URI
import org.slf4j.LoggerFactory
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client

/**
 * Files in an S3-compatible bucket — Cloudflare R2 in production — fetched by the app straight
 * from the bucket's public address, never through this server.
 */
class S3ImageStorage(
    private val client: S3Client,
    private val bucket: String,
    private val publicBaseUrl: String,
) : ImageStorage {

    private val log = LoggerFactory.getLogger(javaClass)

    override val acceptsUploads: Boolean = true

    override fun put(key: String, bytes: ByteArray, contentType: String): String {
        try {
            client.putObject(
                { request ->
                    request.bucket(bucket)
                        .key(key)
                        .contentType(contentType)
                        // Every upload gets a new name, so a stored file never changes and can be
                        // cached for good — the same promise LocalImageStorage makes.
                        .cacheControl(IMMUTABLE)
                },
                RequestBody.fromBytes(bytes),
            )
        } catch (failure: SdkException) {
            throw StorageUnavailableException("Could not store $key", failure)
        }
        return "$publicBaseUrl/$key"
    }

    override fun deleteQuietly(url: String) {
        val prefix = "$publicBaseUrl/"
        if (!url.startsWith(prefix)) return
        try {
            client.deleteObject { it.bucket(bucket).key(url.removePrefix(prefix)) }
        } catch (failure: SdkException) {
            log.warn("Could not delete stored file {}", url, failure)
        }
    }

    companion object {
        private const val IMMUTABLE = "public, max-age=31536000, immutable"

        /**
         * A client for [settings], checked first so a half-configured deployment fails at startup,
         * naming what is missing, rather than at the first upload.
         */
        fun create(settings: S3Properties, publicBaseUrl: String): S3ImageStorage {
            requireComplete(settings, publicBaseUrl)
            val client = S3Client.builder()
                .endpointOverride(URI.create(settings.endpoint))
                .region(Region.of(settings.region))
                .credentialsProvider(
                    StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(settings.accessKeyId, settings.secretAccessKey),
                    ),
                )
                // R2 serves buckets by path, and only checks the checksums S3 itself requires;
                // the SDK's newer default of sending one on every request is what R2 asks
                // clients to turn off.
                .forcePathStyle(true)
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
                .httpClient(UrlConnectionHttpClient.create())
                .build()
            return S3ImageStorage(client, settings.bucket, publicBaseUrl.trimEnd('/'))
        }

        internal fun requireComplete(settings: S3Properties, publicBaseUrl: String) {
            val missing = buildList {
                if (settings.endpoint.isBlank()) add("DZ_S3_ENDPOINT")
                if (settings.bucket.isBlank()) add("DZ_S3_BUCKET")
                if (settings.accessKeyId.isBlank()) add("DZ_S3_ACCESS_KEY_ID")
                if (settings.secretAccessKey.isBlank()) add("DZ_S3_SECRET_ACCESS_KEY")
            }
            require(missing.isEmpty()) {
                "dz.storage.type is s3, but these are not set: ${missing.joinToString()}"
            }
            // The app is served these addresses as they are; one on plain HTTP is blocked on both
            // platforms, and one on localhost is the development default left in by mistake.
            require(publicBaseUrl.startsWith("https://") && "localhost" !in publicBaseUrl) {
                "dz.storage.type is s3, so DZ_STORAGE_PUBLIC_URL must be the bucket's public https address"
            }
        }
    }
}
