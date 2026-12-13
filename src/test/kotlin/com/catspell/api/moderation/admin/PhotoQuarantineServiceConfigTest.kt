package com.catspell.api.moderation.admin

import com.catspell.api.cat.model.CatPhotoRepository
import com.catspell.api.moderation.model.PhotoKind
import com.catspell.api.moderation.service.PhotoQuarantineService
import com.catspell.api.profile.model.UserPhoto
import com.catspell.api.profile.model.UserPhotoRepository
import io.mockk.MockKMatcherScope
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.springframework.transaction.support.TransactionCallback
import org.springframework.transaction.support.TransactionTemplate
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.CopyObjectRequest
import software.amazon.awssdk.services.s3.model.CopyObjectResponse
import software.amazon.awssdk.services.s3.model.CreateBucketRequest
import software.amazon.awssdk.services.s3.model.CreateBucketResponse
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest
import software.amazon.awssdk.services.s3.model.DeleteObjectResponse
import software.amazon.awssdk.services.s3.model.HeadBucketRequest
import software.amazon.awssdk.services.s3.model.NoSuchBucketException
import software.amazon.awssdk.services.s3.model.PutBucketAclRequest
import software.amazon.awssdk.services.s3.model.PutBucketPolicyRequest
import software.amazon.awssdk.services.s3.model.S3Exception
import java.util.Optional
import java.util.UUID

/**
 * D-14 / D-15 at unit level: the quarantine bucket cannot be blank or equal to the public bucket, is created with a plain
 * request only (no policy, no ACL), startup never fails on a storage error, and no public object is deleted before every
 * copy returned.
 */
class PhotoQuarantineServiceConfigTest {

    private val s3 = mockk<S3Client>()
    private val users = mockk<UserPhotoRepository>()
    private val cats = mockk<CatPhotoRepository>()
    private val tx = mockk<TransactionTemplate>()

    private fun service(source: String = "public-bucket", quarantine: String = "quarantine-bucket") =
        PhotoQuarantineService(s3, users, cats, tx, source, quarantine)

    private fun photo(state: String?, vararg keys: String?): Pair<UUID, UserPhoto> {
        val id = UUID.randomUUID()
        return id to UserPhoto(
            id = id, user = mockk(relaxed = true), s3Key = keys[0]!!, thumbnailS3Key = keys.getOrNull(1),
            mediumS3Key = keys.getOrNull(2), displayOrder = 0, contentType = "image/jpeg", status = "REMOVED",
            quarantineState = state
        )
    }

    private fun MockKMatcherScope.copyRequest(key: String) = match<CopyObjectRequest> { it.sourceKey() == key && it.destinationKey() == key }

    private fun MockKMatcherScope.deleteRequest(key: String) = match<DeleteObjectRequest> { it.key() == key && it.bucket() == "public-bucket" }

    // ---- fail-fast validation (D-14) ----

    @Test
    fun `a blank quarantine bucket fails startup without echoing a value`() {
        val e = assertThrows<IllegalArgumentException> { service(quarantine = "  ") }
        assertEquals("storage.s3.quarantine-bucket is required", e.message)
    }

    @Test
    fun `a quarantine bucket equal to the public bucket fails startup without echoing the name`() {
        val e = assertThrows<IllegalArgumentException> { service(source = "shared-bucket-xyz", quarantine = "shared-bucket-xyz") }
        assertEquals("storage.s3.quarantine-bucket must differ from storage.s3.bucket", e.message)
        assertFalse(e.message!!.contains("shared-bucket-xyz"))
    }

    // ---- bucket creation (D-14) ----

    @Test
    fun `ensureBucket creates a missing bucket with one plain request and no policy or ACL`() {
        every { s3.headBucket(any<HeadBucketRequest>()) } throws NoSuchBucketException.builder().build()
        every { s3.createBucket(any<CreateBucketRequest>()) } returns CreateBucketResponse.builder().build()

        service().ensureBucket()

        verify(exactly = 1) { s3.headBucket(any<HeadBucketRequest>()) }
        verify(exactly = 1) { s3.createBucket(match<CreateBucketRequest> { it.bucket() == "quarantine-bucket" }) }
        verify(exactly = 0) { s3.putBucketPolicy(any<PutBucketPolicyRequest>()) }
        verify(exactly = 0) { s3.putBucketAcl(any<PutBucketAclRequest>()) }
        confirmVerified(s3)
    }

    @Test
    fun `ensureBucket leaves an existing bucket alone`() {
        every { s3.headBucket(any<HeadBucketRequest>()) } returns mockk(relaxed = true)

        service().ensureBucket()

        verify(exactly = 0) { s3.createBucket(any<CreateBucketRequest>()) }
    }

    @Test
    fun `ensureBucket swallows a storage failure so startup is not blocked`() {
        every { s3.headBucket(any<HeadBucketRequest>()) } throws RuntimeException("storage down")

        assertDoesNotThrow { service().ensureBucket() }

        every { s3.headBucket(any<HeadBucketRequest>()) } throws NoSuchBucketException.builder().build()
        every { s3.createBucket(any<CreateBucketRequest>()) } throws RuntimeException("storage down")
        assertDoesNotThrow { service().ensureBucket() }
    }

    // ---- ordering (D-15) ----

    @Test
    fun `a row that is not PENDING returns false without any storage call`() {
        val (id, done) = photo("DONE", "a", "b", "c")
        every { users.findById(id) } returns Optional.of(done)
        assertFalse(service().quarantine(PhotoKind.USER, id))

        val missing = UUID.randomUUID()
        every { users.findById(missing) } returns Optional.empty()
        assertFalse(service().quarantine(PhotoKind.USER, missing))

        val (activeId, active) = photo(null, "a")
        every { users.findById(activeId) } returns Optional.of(active)
        assertFalse(service().quarantine(PhotoKind.USER, activeId))

        confirmVerified(s3)
    }

    @Test
    fun `when a copy throws no public object is deleted`() {
        val (id, pending) = photo("PENDING", "orig", "thumb", "mid")
        every { users.findById(id) } returns Optional.of(pending)
        every { s3.copyObject(copyRequest("orig")) } returns CopyObjectResponse.builder().build()
        every { s3.copyObject(copyRequest("thumb")) } throws S3Exception.builder().statusCode(500).build()

        assertThrows<S3Exception> { service().quarantine(PhotoKind.USER, id) }

        verify(exactly = 0) { s3.deleteObject(any<DeleteObjectRequest>()) }
        verify(exactly = 0) { users.markQuarantineDone(any()) }
    }

    @Test
    fun `a missing quarantine bucket is not tolerated as a missing source`() {
        val (id, pending) = photo("PENDING", "orig")
        every { users.findById(id) } returns Optional.of(pending)
        every { s3.copyObject(any<CopyObjectRequest>()) } throws NoSuchBucketException.builder().statusCode(404).build()

        assertThrows<NoSuchBucketException> { service().quarantine(PhotoKind.USER, id) }

        verify(exactly = 0) { s3.deleteObject(any<DeleteObjectRequest>()) }
    }

    @Test
    fun `every copy happens before the first delete and the mark comes last`() {
        val (id, pending) = photo("PENDING", "orig", "thumb", "mid")
        every { users.findById(id) } returns Optional.of(pending)
        every { s3.copyObject(any<CopyObjectRequest>()) } returns CopyObjectResponse.builder().build()
        every { s3.deleteObject(any<DeleteObjectRequest>()) } returns DeleteObjectResponse.builder().build()
        every { users.markQuarantineDone(id) } returns 1
        every { tx.execute(any<TransactionCallback<Int>>()) } answers {
            firstArg<TransactionCallback<Int>>().doInTransaction(mockk(relaxed = true))
        }

        assertTrue(service().quarantine(PhotoKind.USER, id))

        verifyOrder {
            s3.copyObject(copyRequest("orig"))
            s3.copyObject(copyRequest("thumb"))
            s3.copyObject(copyRequest("mid"))
            s3.deleteObject(deleteRequest("orig"))
            s3.deleteObject(deleteRequest("thumb"))
            s3.deleteObject(deleteRequest("mid"))
            users.markQuarantineDone(id)
        }
    }
}
