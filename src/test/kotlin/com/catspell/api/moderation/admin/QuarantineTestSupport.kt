package com.catspell.api.moderation.admin

import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.CreateBucketRequest
import software.amazon.awssdk.services.s3.model.DeleteBucketRequest
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.HeadBucketRequest
import software.amazon.awssdk.services.s3.model.HeadObjectRequest
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request
import software.amazon.awssdk.services.s3.model.NoSuchBucketException
import software.amazon.awssdk.services.s3.model.NoSuchKeyException
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.S3Exception
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/**
 * Storage fixtures of the Phase 21 quarantine tests (D-14, D-15). A plain per-test helper, not a Spring bean: build one
 * in `@BeforeEach` from the autowired [S3Client], the `storage.s3.endpoint` value and the public and quarantine bucket
 * names. It talks to the real MinIO container of `BaseIntegrationTest`.
 */
class QuarantineTestSupport(
    private val s3Client: S3Client,
    private val endpoint: String,
    val publicBucket: String,
    val quarantineBucket: String
) {

    private val http: HttpClient = HttpClient.newHttpClient()

    /** Puts one object per key into [bucket], all with the same [bytes]. */
    fun putObjects(bucket: String, keys: Collection<String>, bytes: ByteArray) {
        keys.forEach { key ->
            s3Client.putObject(
                PutObjectRequest.builder().bucket(bucket).key(key).contentType("image/jpeg").build(),
                RequestBody.fromBytes(bytes)
            )
        }
    }

    /** True when [key] exists in [bucket]; a missing key or bucket is false. */
    fun objectExists(bucket: String, key: String): Boolean =
        try {
            s3Client.headObject(HeadObjectRequest.builder().bucket(bucket).key(key).build())
            true
        } catch (_: NoSuchKeyException) {
            false
        } catch (e: S3Exception) {
            if (e.statusCode() == 404) false else throw e
        }

    fun getBytes(bucket: String, key: String): ByteArray =
        s3Client.getObjectAsBytes(GetObjectRequest.builder().bucket(bucket).key(key).build()).asByteArray()

    /** Deletes every object of [bucket], then the bucket itself. A bucket that does not exist is left alone. */
    fun dropBucket(bucket: String) {
        if (!bucketExists(bucket)) return
        var token: String? = null
        do {
            val page = s3Client.listObjectsV2(ListObjectsV2Request.builder().bucket(bucket).continuationToken(token).build())
            page.contents().forEach { s3Client.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(it.key()).build()) }
            token = if (page.isTruncated) page.nextContinuationToken() else null
        } while (token != null)
        s3Client.deleteBucket(DeleteBucketRequest.builder().bucket(bucket).build())
    }

    /** Creates [bucket] with a plain request when it does not exist (private by default, no policy). */
    fun createBucket(bucket: String) {
        if (!bucketExists(bucket)) s3Client.createBucket(CreateBucketRequest.builder().bucket(bucket).build())
    }

    private fun bucketExists(bucket: String): Boolean =
        try {
            s3Client.headBucket(HeadBucketRequest.builder().bucket(bucket).build())
            true
        } catch (_: NoSuchBucketException) {
            false
        } catch (e: S3Exception) {
            if (e.statusCode() == 404) false else throw e
        }

    /** HTTP status of an anonymous GET (no Authorization header) of `path` below the path-style [endpoint]. */
    fun anonymousGetStatus(bucket: String, key: String): Int = anonymousGet("/$bucket/$key")

    /** HTTP status of an anonymous GET of the bucket root listing. */
    fun anonymousListStatus(bucket: String): Int = anonymousGet("/$bucket/")

    private fun anonymousGet(path: String): Int {
        val request = HttpRequest.newBuilder(URI.create(endpoint.trimEnd('/') + path)).GET().build()
        return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode()
    }
}
