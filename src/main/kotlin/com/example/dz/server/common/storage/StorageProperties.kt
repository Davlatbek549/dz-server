package com.example.dz.server.common.storage

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Where uploaded files (profile photos and banners) are kept.
 *
 * @param type [StorageType.LOCAL] keeps them in [localDirectory] and serves them from this server at
 *   `/files`. [StorageType.S3] keeps them in an S3-compatible bucket described by [s3], which is how
 *   production uses Cloudflare R2. [StorageType.NONE] refuses uploads: the right answer on a host
 *   whose disk is wiped on every deploy, where a "successful" upload would vanish with the next
 *   release.
 * @param localDirectory relative paths resolve against the directory the server was started in.
 * @param publicBaseUrl the address files are fetched from, without a trailing slash. Stored photo
 *   addresses start with it, which is also how a stored address is recognised as one of ours. For
 *   [StorageType.S3] it is the bucket's public address (an R2 `r2.dev` URL or a custom domain), not
 *   the API endpoint.
 */
@ConfigurationProperties(prefix = "dz.storage")
data class StorageProperties(
    val type: StorageType = StorageType.LOCAL,
    val localDirectory: String = "data/uploads",
    val publicBaseUrl: String = "http://localhost:8080/files",
    val s3: S3Properties = S3Properties(),
)

enum class StorageType { LOCAL, S3, NONE }

/**
 * An S3-compatible bucket. For R2, [endpoint] is `https://<account id>.r2.cloudflarestorage.com`,
 * [region] stays `auto`, and the keys come from an R2 API token with Object Read & Write on the
 * bucket.
 */
data class S3Properties(
    val endpoint: String = "",
    val bucket: String = "",
    val region: String = "auto",
    val accessKeyId: String = "",
    val secretAccessKey: String = "",
)
