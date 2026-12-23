package looksee.angelll.com.models

import java.io.FileNotFoundException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.coroutines.runBlocking
import looksee.angelll.com.subscription.CheckoutPrepareRequest
import looksee.angelll.com.subscription.CheckoutPreparation
import looksee.angelll.com.subscription.CheckoutService
import looksee.angelll.com.subscription.OrderCheckResult
import looksee.angelll.com.subscription.SubscriptionAccountState
import looksee.angelll.com.subscription.SubscriptionCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LookSeeParityTest {

    // --- 1. LookSeeFailure HTTP & Local Mapping ---

    @Test
    fun deletionBlocked409SetsBlockedFlagAndCode() {
        val body = """{"error":"Landmark deletion has been requested. Uploads are blocked.","requestId":"123e4567-e89b-12d3-a456-426614174000"}"""
        val failure = LookSeeFailure.http(409, body, "Start upload", "UPL-INIT")

        assertTrue(failure.blocked)
        assertEquals("UPL-INIT-409-DELETION", failure.code)
        assertEquals("123e4567-e89b-12d3-a456-426614174000", failure.requestID)
    }

    @Test
    fun moderationAndDuplicateConflictsMapToSpecificCodes() {
        val mod = LookSeeFailure.http(
            409,
            """{"error":"This landmark is rejected or under manual review. Please resolve or appeal it before uploading new media."}""",
            "Start upload",
            "UPL-INIT",
        )
        assertEquals("UPL-INIT-409-MODERATION", mod.code)
        assertFalse(mod.blocked)

        val dup = LookSeeFailure.http(
            409,
            """{"code":"DUPLICATE_SUBMISSION"}""",
            "Finish upload",
            "UPL-SAVE",
        )
        assertEquals("UPL-SAVE-409-DUPLICATE", dup.code)
    }

    @Test
    fun subscriptionExpiredAndHeaderRequestIdAreExtracted() {
        val failure = LookSeeFailure.http(
            403,
            """{"errorCode":"ERR_SUBSCRIPTION_EXPIRED"}""",
            "Start upload",
            "UPL-INIT",
            headers = mapOf("X-Amzn-RequestId" to "ABCDEF1234567890"),
        )
        assertEquals("UPL-INIT-403-SUBSCRIPTION", failure.code)
        assertEquals("ABCDEF1234567890", failure.requestID)
    }

    @Test
    fun localErrorsAndSaveHintMapCleanly() {
        val offline = LookSeeFailure.local(UnknownHostException("no dns"), "Start upload", "UPL-INIT")
        assertEquals("UPL-INIT-NET-OFFLINE", offline.code)
        assertTrue(offline.reason.contains("offline", ignoreCase = true))

        val timeout = LookSeeFailure.local(SocketTimeoutException("slow"), "Finish upload", "UPL-SAVE")
        assertEquals("UPL-SAVE-NET-TIMEOUT", timeout.code)
        assertTrue(timeout.reason.contains("Check upload history before resending."))

        val missing = LookSeeFailure.local(FileNotFoundException("gone"), "Upload media", "UPL-SEND")
        assertEquals("UPL-SEND-FILE-MISSING", missing.code)
    }

    @Test
    fun uploadReportFieldsRoundTrip() {
        val failure = LookSeeFailure.http(
            503,
            "",
            "Finish upload",
            "UPL-SAVE",
            headers = mapOf("x-request-id" to "123e4567-e89b-12d3-a456-426614174000"),
        )
        val parsed = UploadReportFields.parse(failure.report)

        assertNotNull(parsed)
        assertEquals("Upload confirmation", parsed!!.stage)
        assertEquals("UPL-SAVE-503-HTTP", parsed.code)
        assertEquals("503", parsed.http)
        assertEquals("123e4567-e89b-12d3-a456-426614174000", parsed.request)
        assertFalse(parsed.simulated)
    }

    // --- 2. CheckoutService: orderId, Confirmed, and check_order polling ---

    @Test
    fun checkoutPrepareDecodesOrderIdAndImmediateConfirmed(): Unit = runBlocking {
        val account = SubscriptionAccountState(isSignedIn = true, userId = "u1", userEmail = "a@b.com")
        val req = CheckoutPrepareRequest.yearly(account, SubscriptionCatalog.plans[0], SubscriptionCatalog.addOns[0])

        val readyHttp = RecordingBusinessHttpClient(
            jsonResponse("""{"setupIntent":"pi_123","customer":"cus_1","ephemeralKey":"ek_1","publishableKey":"pk_test_1","orderId":"ord_99"}"""),
        )
        val ready = CheckoutService(readyHttp).prepare(req) as CheckoutPreparation.Ready
        assertEquals("ord_99", ready.session.orderId)
        assertFalse(ready.session.isSetupIntent)

        val confirmedHttp = RecordingBusinessHttpClient(
            jsonResponse("""{"confirmed":true,"orderId":"ord_fast"}"""),
        )
        val confirmed = CheckoutService(confirmedHttp).prepare(req) as CheckoutPreparation.Confirmed
        assertEquals("ord_fast", confirmed.orderId)
    }

    @Test
    fun waitForOrderConfirmationHandlesConfirmedAndRejected(): Unit = runBlocking {
        val confirmedHttp = RecordingBusinessHttpClient(
            jsonResponse("""{"confirmed":false}"""),
            jsonResponse("""{"confirmed":true,"activePlanCents":2500,"activePlanYears":3,"isFreeTrial":false}"""),
        )
        val ok = CheckoutService(confirmedHttp).waitForOrderConfirmation("ord_1", maxAttempts = 3, delayMillis = 1L)
        assertTrue(ok is OrderCheckResult.Confirmed)
        assertEquals(2500, (ok as OrderCheckResult.Confirmed).activePlanCents)
        assertEquals(3, ok.activePlanYears)

        val rejectedHttp = RecordingBusinessHttpClient(
            jsonResponse("""{"rejected":true,"error":"Free trial already used."}"""),
        )
        val rej = CheckoutService(rejectedHttp).waitForOrderConfirmation("ord_2", maxAttempts = 2, delayMillis = 1L)
        assertTrue(rej is OrderCheckResult.Rejected)
        assertEquals("Free trial already used.", (rej as OrderCheckResult.Rejected).message)
    }

    // --- 3. BusinessLandmark Moderation, Trained & Duplicate Helpers ---

    @Test
    fun businessLandmarkComputedStatesMatchIos() {
        val rejected = BusinessLandmark(
            landmarkId = "l1",
            label = "Test",
            status = "REJECTED",
            appealStatus = "DENIED",
            duplicateWarningLandmarkId = "l0",
            duplicateWarningLabel = "Existing Sign",
            duplicateWarningDismissed = false,
        )
        assertTrue(rejected.isRejected)
        assertTrue(rejected.isModerationLocked)
        assertTrue(rejected.hasExhaustedAppeal)
        assertFalse(rejected.isAlreadyTrained)
        assertTrue(rejected.hasActiveDuplicateWarning)
        assertEquals("Existing Sign", rejected.duplicateWarningDisplayLabel)

        val trained = BusinessLandmark(landmarkId = "l2", label = "Trained", status = "ACTIVE", isTrained = true)
        assertTrue(trained.isAlreadyTrained)
        assertFalse(trained.isModerationLocked)
        assertNull(trained.rejectionReason)
    }
}
