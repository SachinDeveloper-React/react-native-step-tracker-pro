package com.steptrackerpro

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.steptrackerpro.core.ActivityEvent
import com.steptrackerpro.core.ActivityState
import com.steptrackerpro.core.ConfigStore
import com.steptrackerpro.core.DateKeys
import com.steptrackerpro.core.DayTotals
import com.steptrackerpro.core.SyncTarget
import com.steptrackerpro.core.IntegrityEvent
import com.steptrackerpro.core.IntegrityFlag
import com.steptrackerpro.core.JsonMaps
import com.steptrackerpro.core.MinuteSample
import com.steptrackerpro.core.RemoteSyncStatus
import com.steptrackerpro.core.SnapshotPart
import com.steptrackerpro.core.StepStateStore
import com.steptrackerpro.core.StepTrackerConfig
import com.steptrackerpro.core.StepTrackerCore
import android.content.Intent
import com.steptrackerpro.health.HealthConnectManager
import com.steptrackerpro.integrity.ActivityRecognitionBridge
import com.steptrackerpro.service.BootReceiver
import com.steptrackerpro.integrity.DeviceAttestation
import androidx.work.await
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * The integrity layer end to end, through the real core, database and
 * Keystore: a swing gadget's metronomic count and a charger are fed in as
 * sensor samples, the verdict flags them, exclude mode takes them out of the
 * resolved number, the event log records what happened, and a signed
 * snapshot verifies against the attested key.
 */
@RunWith(AndroidJUnit4::class)
class IntegrityPipelineTest {

    private lateinit var context: Context
    private lateinit var core: StepTrackerCore

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(StepStateStore.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences(ConfigStore.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        core = StepTrackerCore.get(context)
        core.updateConfig(StepTrackerConfig(fraudDetectionEnabled = true))
        // The core outlives a test: whatever the last one told it Activity
        // Recognition had said is forgotten with its config.
        core.onActivityStopped()
        // A tracker that never started keeps its background jobs, and a
        // retention pass running under a test would delete its old rows.
        androidx.work.WorkManager.getInstance(context).cancelAllWork().await()
        core.clearHistory()
        core.integrity.flush()
        core.state.activeDate = DateKeys.today()
    }

    private fun scheduled(name: String) = runBlocking {
        androidx.work.WorkManager.getInstance(context)
            .getWorkInfosForUniqueWorkFlow(name).first().any { !it.state.isFinished }
    }

    /** Waits for [condition], which the write lane is about to make true. */
    private fun eventually(condition: suspend () -> Boolean) = runBlocking {
        val until = System.currentTimeMillis() + 10_000L
        while (!condition()) {
            assertTrue("timed out waiting", System.currentTimeMillis() < until)
            kotlinx.coroutines.delay(50)
        }
    }

    @Test
    fun aSwingGadgetIsFlaggedExcludedLoggedAndSigned() = runBlocking {
        val today = DateKeys.today()
        val now = System.currentTimeMillis()
        // 40 minutes of history are needed inside today.
        val start = (now - 45 * 60_000L) / 60_000L * 60_000L
        assumeTrue(DateKeys.of(start) == today)

        // An install's first reading is credited in one go and never observed.
        var raw = 1_000f
        core.engine.onCounterSample(raw, start - 1_000L)
        // 35 minutes at exactly 110 steps a minute, two samples a minute.
        for (i in 0 until 70) {
            raw += 55f
            core.engine.onCounterSample(raw, start + i * 30_000L + 29_000L)
        }
        // Then three minutes on a charger at a human pace.
        core.integrity.setCharging(true, announce = true)
        val charged = start + 36 * 60_000L
        for (i in 0 until 6) {
            raw += if (i % 2 == 0) 48f else 57f
            core.engine.onCounterSample(raw, charged + i * 30_000L + 29_000L)
        }
        core.integrity.setCharging(false, announce = true)

        val device = core.engine.snapshot().steps
        val report = core.integrity.report(today)
        @Suppress("UNCHECKED_CAST")
        val flags = report["flags"] as List<Map<String, Any?>>
        val steady = flags.single { it["type"] == IntegrityFlag.STEADY_CADENCE }
        assertEquals("strong", steady["severity"])
        assertTrue((steady["steps"] as Int) >= 30 * 110)
        assertTrue(flags.any { it["type"] == IntegrityFlag.CHARGING })
        val suspect = report["suspectSteps"] as Int
        assertTrue(suspect in 3_300..device)

        // Flag mode changes no number.
        assertEquals(device, core.resolveDay(today).totals.steps)
        assertEquals(suspect, core.resolveDay(today).totals.suspectSteps)

        // Exclude mode takes the suspect steps out of the resolved day and the live view.
        core.updateConfig(core.config().copy(fraudMode = "exclude"))
        val excluded = core.resolveDay(today)
        assertEquals(device - suspect, excluded.totals.steps)
        assertEquals(suspect, excluded.suspectStepsExcluded)
        assertEquals(device - suspect, core.displaySnapshot().steps)

        // The event log saw the charger and the mode change.
        val types = core.integrity.report(today)["events"].let { list ->
            @Suppress("UNCHECKED_CAST")
            (list as List<Map<String, Any?>>).map { it["type"] }
        }
        assertTrue(IntegrityEvent.CHARGING_STARTED in types)
        assertTrue(IntegrityEvent.CHARGING_STOPPED in types)
        assertTrue(IntegrityEvent.CONFIG_CHANGED in types)

        // Attest, sign, verify against the attested public key.
        val attestation = DeviceAttestation.attest(context, "server-challenge-1".toByteArray())
        @Suppress("UNCHECKED_CAST")
        assertFalse((attestation["certificateChain"] as List<String>).isEmpty())
        val snapshot = core.verificationSnapshot(today, sign = true, nonce = "n-42")
        @Suppress("UNCHECKED_CAST")
        val signature = snapshot["signature"] as Map<String, Any?>
        assertEquals(attestation["keyId"], signature["keyId"])
        val payload = signature["signedPayload"] as String
        val publicKey = KeyFactory.getInstance("EC").generatePublic(
            X509EncodedKeySpec(Base64.getDecoder().decode(attestation["publicKey"] as String))
        )
        val verifier = Signature.getInstance("SHA256withECDSA").apply {
            initVerify(publicKey)
            update(payload.toByteArray(Charsets.UTF_8))
        }
        assertTrue(verifier.verify(Base64.getDecoder().decode(signature["value"] as String)))
        // What was signed is the snapshot itself, nonce included, versioned
        // so a server can pick its parser first.
        val signed = JsonMaps.parse(payload)
        assertEquals("n-42", signed["nonce"])
        assertEquals(StepTrackerCore.SNAPSHOT_SCHEMA_VERSION, (signed["schemaVersion"] as Number).toInt())
        assertEquals(BuildConfig.LIBRARY_VERSION, signed["libraryVersion"])
        assertEquals(snapshot.keys.first(), "schemaVersion")
        assertEquals(device, (signed["deviceSteps"] as Number).toInt())
        assertEquals(suspect, (signed["suspectSteps"] as Number).toInt())
        // A 2.0-shaped call carries none of the evidence parts.
        assertFalse("include" in signed || "minutes" in signed)
        // This test app holds no Health Connect grant: sources were not asked,
        // and the signed payload says so rather than just being empty.
        assertEquals("not_consulted", signed["sourcesStatus"])

        // With include, the evidence is inside the signed payload itself.
        val full = core.verificationSnapshot(
            today, sign = true, nonce = "n-43",
            include = SnapshotPart.entries.toSet(),
            recordTypes = HealthConnectManager.RecordType.entries.toSet()
        )
        @Suppress("UNCHECKED_CAST")
        val fullPayload = JsonMaps.parse((full["signature"] as Map<String, Any?>)["signedPayload"] as String)
        assertEquals(listOf("minutes", "motionWindows", "healthConnectRecords"), fullPayload["include"])
        @Suppress("UNCHECKED_CAST")
        val minutes = fullPayload["minutes"] as List<Map<String, Any?>>
        // The swing gadget's minutes, each with its steps, are what was signed.
        assertTrue(minutes.size >= 35)
        assertTrue(minutes.all { (it["steps"] as Number).toInt() + (it["untimedSteps"] as Number).toInt() > 0 })
        assertEquals(emptyList<Any>(), fullPayload["motionWindows"])
        // This test app declares no Health Connect permission, so the
        // records are absent - and the snapshot says why.
        @Suppress("UNCHECKED_CAST")
        val records = fullPayload["healthConnectRecords"] as Map<String, Any?>
        assertTrue(records["status"] in setOf("unavailable", "not_granted"))
        assertEquals(listOf("steps", "distance"), records["recordTypes"])
        assertEquals(emptyList<Any>(), records["records"])
        // Each evidence list says whether it is being recorded.
        assertEquals("enabled", fullPayload["minutesStatus"])
        assertEquals("disabled", fullPayload["motionWindowsStatus"])

        // Signed only: the signature block alone, the snapshot in it once.
        val only = core.verificationSnapshot(
            today, sign = true, nonce = "n-44", include = setOf(SnapshotPart.MINUTES), signedOnly = true
        )
        assertEquals(setOf("keyId", "algorithm", "value", "attested", "signedPayload", "payloadSha256"), only.keys)
        val onlyPayload = only["signedPayload"] as String
        val onlyVerifier = Signature.getInstance("SHA256withECDSA").apply {
            initVerify(publicKey)
            update(onlyPayload.toByteArray(Charsets.UTF_8))
        }
        assertTrue(onlyVerifier.verify(Base64.getDecoder().decode(only["value"] as String)))
        assertEquals("n-44", JsonMaps.parse(onlyPayload)["nonce"])
    }

    @Test
    fun aRefusedUploadIsKeptUntilTheCredentialsChange() {
        val state = core.state
        core.updateConfig(core.config().copy(remoteSyncUrl = "https://api.example.com/steps"))
        val first = state.beginRemoteAttempt()
        state.recordRemoteFailure(first, RemoteSyncStatus.UNAUTHORIZED, 401, "Upload refused: HTTP 401", retryable = false)
        var status = state.remoteSyncStatus()
        assertTrue(status.authFailed)
        assertEquals(1, status.consecutiveFailures)
        assertEquals(401, status.lastFailure?.status)

        // A server error after it is not an auth failure, and counts up.
        state.recordRemoteFailure(state.beginRemoteAttempt(), RemoteSyncStatus.HTTP_ERROR, 503, "Upload failed: HTTP 503", retryable = true)
        status = state.remoteSyncStatus()
        assertEquals(2, status.consecutiveFailures)
        assertFalse(status.authFailed)

        // Refused again, then new headers from JS clear it - no clock involved.
        state.recordRemoteFailure(state.beginRemoteAttempt(), RemoteSyncStatus.FORBIDDEN, 403, "Upload refused: HTTP 403", retryable = false)
        assertTrue(state.remoteSyncStatus().authFailed)
        core.updateConfig(core.config().copy(remoteSyncHeaders = mapOf("Authorization" to "Bearer new")))
        assertFalse(state.remoteSyncStatus().authFailed)

        // An attempt that read the old credentials and is refused after the
        // change is not the current state either.
        val stale = RemoteSyncStatus(
            lastFailure = RemoteSyncStatus.Failure(0L, RemoteSyncStatus.FORBIDDEN, 403, "", false, first.generation, 99L),
            credentialsGeneration = state.remoteSyncStatus().credentialsGeneration
        )
        assertFalse(stale.authFailed)

        // An accepted upload resets the count and keeps the failure as history.
        state.recordRemoteSuccess(state.beginRemoteAttempt())
        status = state.remoteSyncStatus()
        assertEquals(0, status.consecutiveFailures)
        assertEquals(RemoteSyncStatus.FORBIDDEN, status.lastFailure?.reason)
    }

    @Test
    fun withoutPlayServicesActivityRecognitionIsUnavailableNotACrash() = runBlocking {
        // The test APK does not ship play-services-location: the probe must
        // come back false, and asking for it must be a quiet no-op.
        assertFalse(ActivityRecognitionBridge.isAvailable())
        assertFalse(ActivityRecognitionBridge.start(context))
        ActivityRecognitionBridge.stop(context)
        core.updateConfig(core.config().copy(fraudActivityRecognition = true))
        @Suppress("UNCHECKED_CAST")
        val activity = core.integrity.report(DateKeys.today())["activityRecognition"] as Map<String, Any?>
        assertEquals(true, activity["requested"])
        assertEquals(false, activity["available"])
    }

    @Test
    fun aRebootIsLoggedOncePerBootCountNotPerBroadcast() = runBlocking {
        context.getSharedPreferences("StepTrackerProBoot", Context.MODE_PRIVATE).edit().clear().commit()
        val receiver = BootReceiver()
        // BOOT_COMPLETED, then the same boot again, then a forged QUICKBOOT_POWERON.
        receiver.onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        receiver.onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        receiver.onReceive(context, Intent("android.intent.action.QUICKBOOT_POWERON"))
        @Suppress("UNCHECKED_CAST")
        val reboots = (core.integrity.report(DateKeys.today())["events"] as List<Map<String, Any?>>)
            .filter { it["type"] == IntegrityEvent.REBOOT }
        assertEquals(1, reboots.size)
        @Suppress("UNCHECKED_CAST")
        assertEquals(true, (reboots.single()["detail"] as Map<String, Any?>)["verified"])
    }

    @Test
    fun healthConnectPermissionsTheAppDoesNotDeclareAreReported() {
        // From 2.0 the library manifest declares none, and this test app adds none.
        val undeclared = core.healthConnect.undeclaredPermissions(HealthConnectManager.PermissionScope())
        assertTrue(HealthConnectManager.READ_PERMISSIONS.all { it in undeclared })
        assertTrue(HealthConnectManager.WRITE_PERMISSIONS.all { it in undeclared })
        // Nothing the sensor-only mode needs is missing.
        val declared = com.steptrackerpro.util.PermissionHelper.declaredPermissions(context)
        assertTrue("android.permission.ACTIVITY_RECOGNITION" in declared)
        assertFalse("android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" in declared)
    }

    @Test
    fun theRequestFitsTheManifestAndOnlyStepsCanFailIt() = runBlocking {
        // This test app declares no Health Connect permission at all.
        val scope = core.permissionScope()
        // Writes are on by default, but with no WRITE_STEPS they are not asked for.
        assertFalse(scope.write)
        assertEquals(setOf(HealthConnectManager.ReadType.STEPS), scope.readTypes)
        // Only READ_STEPS is left to fail the request.
        assertEquals(
            setOf(HealthConnectManager.ReadType.STEPS.permission),
            core.healthConnect.undeclaredPermissions(scope)
        )
        // The status still lists everything config would use, for the developer.
        @Suppress("UNCHECKED_CAST")
        val undeclared = core.healthConnect.status(scope)["undeclaredPermissions"] as List<String>
        assertTrue(undeclared.containsAll(HealthConnectManager.READ_PERMISSIONS + HealthConnectManager.WRITE_PERMISSIONS))
        assertEquals(false, core.healthConnect.status(scope)["stepsGranted"])
    }

    @Test
    fun aKeyASnapshotMadeIsNotTakenForAnAttestedOne() {
        val store = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (store.containsAlias(DeviceAttestation.ALIAS)) store.deleteEntry(DeviceAttestation.ALIAS)
        context.getSharedPreferences("StepTrackerProIntegrity", Context.MODE_PRIVATE).edit().clear().commit()

        // A signed snapshot before any attestDevice() makes a key of its own...
        DeviceAttestation.sign(context, "payload".toByteArray())
        assertTrue(DeviceAttestation.hasKey())
        // ...which no server has seen: not "attested already", not for uploads.
        assertFalse(DeviceAttestation.hasAttestedKey(context))
        assertEquals(DeviceAttestation.CREATED_BY_SIGN, DeviceAttestation.describe(context)!!["createdBy"])

        DeviceAttestation.attest(context, "challenge-7".toByteArray())
        assertTrue(DeviceAttestation.hasAttestedKey(context))
        assertEquals(DeviceAttestation.CREATED_BY_ATTEST, DeviceAttestation.describe(context)!!["createdBy"])
    }

    @Test
    fun retentionKeepsDaysASyncTargetHasNotAccepted() = runBlocking {
        val repo = core.repository
        val today = DateKeys.today()
        val old = DateKeys.minusDays(today, 60)
        val older = DateKeys.minusDays(today, 61)
        val ancient = DateKeys.minusDays(today, 400)
        for (date in listOf(old, older, ancient)) repo.saveDay(DayTotals(date, 1_000, 700.0, 30.0))
        repo.markSynced(SyncTarget.REMOTE, listOf(repo.getDay(older)))
        // The evidence a full upload's integrity report is built from.
        val oldMinute = DateKeys.startOfDayMillis(old) + 9 * 3_600_000L
        val olderMinute = DateKeys.startOfDayMillis(older) + 9 * 3_600_000L
        repo.addMinutes(listOf(MinuteSample(oldMinute, 110), MinuteSample(olderMinute, 110)))
        repo.addEvent(IntegrityEvent(oldMinute, IntegrityEvent.REBOOT))
        repo.addEvent(IntegrityEvent(olderMinute, IntegrityEvent.REBOOT))

        // Remote in use: the day not yet uploaded survives a 35-day window,
        // the uploaded one does not, and nothing survives past a year.
        repo.prune(35, keepUnsyncedRemote = true)
        assertEquals(1_000, repo.getDay(old).steps)
        assertEquals(0, repo.getDay(older).steps)
        assertEquals(0, repo.getDay(ancient).steps)
        // The kept day keeps its minutes and events; the uploaded one does not.
        assertEquals(1, repo.minutes(old, old).size)
        assertEquals(0, repo.minutes(older, older).size)
        assertEquals(1, repo.events(DateKeys.startOfDayMillis(old), DateKeys.endOfDayMillis(old)).size)
        assertEquals(0, repo.events(DateKeys.startOfDayMillis(older), DateKeys.endOfDayMillis(older)).size)

        // No target in use: retention is retention.
        repo.prune(35)
        assertEquals(0, repo.getDay(old).steps)
        assertEquals(0, repo.minutes(old, old).size)
    }

    @Test
    fun aDayThatGrewWhileItWasSyncingStaysQueued() = runBlocking {
        val repo = core.repository
        val yesterday = DateKeys.yesterday()
        val before = DateKeys.minusDays(yesterday, 1)
        for (target in SyncTarget.entries) {
            repo.clear()
            repo.saveDay(DayTotals(before, 4_000, 2_800.0, 120.0))
            repo.saveDay(DayTotals(yesterday, 6_000, 4_200.0, 180.0))
            // A sync reads what is pending and sends it, and while it is in
            // flight the morning's first sample backfills yesterday.
            val sent = repo.unsynced(target)
            repo.addToDay(yesterday, 300, core.metrics)
            repo.markSynced(target, sent)
            // The day that did not change is done; the one that grew is
            // still queued, with its new total, until that is sent.
            val pending = repo.unsynced(target)
            assertEquals(listOf(yesterday), pending.map { it.date })
            assertEquals(6_300, pending.single().steps)
            repo.markSynced(target, pending)
            assertTrue(repo.unsynced(target).isEmpty())
        }
    }

    @Test
    fun onlyTargetsInUseHaveAnythingPending() = runBlocking {
        val repo = core.repository
        val today = DateKeys.today()
        val yesterday = DateKeys.yesterday()
        repo.saveDay(DayTotals(yesterday, 6_000, 4_200.0, 180.0))
        repo.saveDay(DayTotals(today, 1_000, 700.0, 30.0))
        assertEquals(0, repo.countPending(remote = false, health = false, today = today))
        // Health Connect sync writes today on every pass and never marks it,
        // so today never waits on it; an endpoint has both days to accept.
        assertEquals(1, repo.countPending(remote = false, health = true, today = today))
        assertEquals(2, repo.countPending(remote = true, health = false, today = today))
        assertEquals(2, repo.countPending(remote = true, health = true, today = today))
        repo.markSynced(SyncTarget.HEALTH_CONNECT, listOf(repo.getDay(yesterday)))
        assertEquals(0, repo.countPending(remote = false, health = true, today = today))

        // No URL, and no Health Connect grant in this test app: nothing is
        // waiting on anything, however many rows are unmarked.
        core.updateConfig(core.config().copy(remoteSyncUrl = null))
        assertEquals(0, core.pendingSyncCount())
        core.updateConfig(core.config().copy(remoteSyncUrl = "https://example.com/steps"))
        assertEquals(2, core.pendingSyncCount())
    }

    @Test
    fun aStoppedTrackerGetsNoBackgroundWorkBackFromTheNextLaunch() {
        // No remote URL: a scheduled upload would really go out from here.
        val mirror = com.steptrackerpro.sync.HealthConnectSyncWorker.NAME
        val retention = com.steptrackerpro.sync.RetentionWorker.NAME

        // Tracking on: a config change schedules the background work.
        core.state.shouldAutoStart = true
        core.updateConfig(core.config().copy(healthConnectEnabled = true, healthConnectWriteEnabled = true))
        assertTrue(scheduled(mirror))
        assertTrue(scheduled(retention))

        // stopTracking() records the stop and cancels it...
        core.state.shouldAutoStart = false
        core.state.stoppedByUser = true
        com.steptrackerpro.sync.SyncScheduler.cancelAll(context)
        // ...and the next launch's initialize() runs the config through again.
        core.updateConfig(core.config())
        assertFalse(scheduled(mirror))
        assertFalse(scheduled(retention))
    }

    @Test
    fun aTrackerThatNeverStartedKeepsItsBackgroundWork() = runBlocking {
        // An app that only reads Health Connect, or a user who never allowed
        // activity recognition: tracking never started, and never stopped.
        try {
            core.updateConfig(core.config().copy(healthConnectEnabled = true, healthConnectWriteEnabled = true))
            assertTrue(scheduled(com.steptrackerpro.sync.HealthConnectSyncWorker.NAME))
            assertTrue(scheduled(com.steptrackerpro.sync.RetentionWorker.NAME))
        } finally {
            androidx.work.WorkManager.getInstance(context).cancelAllWork().await()
        }
    }

    @Test
    fun aReadAfterMidnightIsOfTheNewDayWithoutAStep() = runBlocking {
        val today = DateKeys.today()
        val yesterday = DateKeys.yesterday()
        val events = java.util.concurrent.CopyOnWriteArrayList<Pair<String, Map<String, Any?>>>()
        val subscriber = com.steptrackerpro.util.StepEventBus.Subscriber { name, payload -> events += name to payload }
        com.steptrackerpro.util.StepEventBus.subscribe(subscriber)
        try {
            // 900 steps yesterday, and none since midnight to end the day.
            core.state.activeDate = yesterday
            core.state.stepsToday = 900

            // getStepsForDate(today) and getCurrentStepSource() read this.
            val resolved = core.resolveDay(today)
            assertEquals(today, resolved.totals.date)
            assertEquals(0, resolved.totals.steps)
            assertEquals(today, core.engine.snapshot().date)

            // A read of yesterday waits for its close: saved and announced.
            assertEquals(900, core.dayTotals(yesterday).steps)
            val dayChanged = events.single { it.first == com.steptrackerpro.util.StepEventBus.Events.DAY_CHANGED }.second
            assertEquals(yesterday, dayChanged["previousDate"])
            assertEquals(900, dayChanged["previousDaySteps"])
            // And the live count moved on without a step to carry it.
            val live = events.last { it.first == com.steptrackerpro.util.StepEventBus.Events.STEPS_CHANGED }.second
            assertEquals(today, live["date"])
            assertFalse(core.rollDayIfDue())
        } finally {
            com.steptrackerpro.util.StepEventBus.unsubscribe(subscriber)
        }
    }

    @Test
    fun aReadOfYesterdayWaitsForTheCloseToLand() = runBlocking {
        val yesterday = DateKeys.yesterday()
        // Yesterday as committed - 900 - and the five steps since, still in
        // memory when midnight came.
        core.repository.saveDay(DayTotals(yesterday, 900, 630.0, 27.0))
        core.state.activeDate = yesterday
        core.state.stepsToday = 905
        // getYesterdaySteps() at the first open of the morning.
        assertEquals(905, core.resolveDay(yesterday).totals.steps)
        assertEquals(905, core.history(yesterday, yesterday).single().steps)
    }

    @Test
    fun aReadOfYesterdayRightAfterALateBatchIncludesIt() = runBlocking {
        val today = DateKeys.today()
        val yesterday = DateKeys.yesterday()
        val midnight = DateKeys.startOfDayMillis(today)
        core.state.activeDate = yesterday
        core.state.anchorValue = 10_000f
        core.state.anchorSteps = 0
        core.state.lastRawValue = 10_000f
        core.state.stepsToday = 900
        core.state.lastEventAt = midnight - 11 * 60_000L
        core.state.bootId = com.steptrackerpro.core.StepCounterEngine.currentBootId()
        core.state.lastElapsedRealtime = android.os.SystemClock.elapsedRealtime()
        // The screen came on and closed the day; then the batch was read.
        assertTrue(core.rollDayIfDue())
        // Its first sample closes the gap since 23:49, recovered; the next
        // was watched being taken at 23:55, and is owed to yesterday.
        core.engine.onCounterSample(10_010f, midnight - 10 * 60_000L, timed = true)
        core.engine.onCounterSample(10_110f, midnight - 5 * 60_000L, timed = true)

        // getYesterdaySteps() at once, before the owed steps' delay is up.
        assertEquals(1_010, core.resolveDay(yesterday).totals.steps)
        assertEquals(10, core.dayTotals(yesterday).recoveredSteps)
        assertEquals(0, core.dayTotals(today).steps)
    }

    @Test
    fun aShakerRunUpToMidnightIsJudgedOnTheDayItCountsFor() = runBlocking {
        val today = DateKeys.today()
        val yesterday = DateKeys.yesterday()
        val midnight = DateKeys.startOfDayMillis(today)
        // Yesterday at 23:29, nothing yet; the phone goes to sleep with a
        // shaker on it until midnight, and wakes at 00:05.
        core.state.activeDate = yesterday
        core.state.anchorValue = 10_000f
        core.state.anchorSteps = 0
        core.state.lastRawValue = 10_000f
        core.state.stepsToday = 0
        core.state.lastEventAt = midnight - 31 * 60_000L
        core.state.bootId = com.steptrackerpro.core.StepCounterEngine.currentBootId()
        core.state.lastElapsedRealtime = android.os.SystemClock.elapsedRealtime()
        // The screen came on and ended the day before the batch was read.
        assertTrue(core.rollDayIfDue())
        assertEquals(0, core.dayTotals(yesterday).steps)

        // Thirty minutes at 260 a minute, one sample every half minute,
        // delivered late in one go.
        var raw = 10_000f
        for (i in 0 until 60) {
            raw += 130f
            core.engine.onCounterSample(raw, midnight - 30 * 60_000L + i * 30_000L, timed = true)
        }

        // Counted on yesterday, where they were taken - none of it today...
        eventually { core.repository.getDay(yesterday).steps == 7_800 }
        assertEquals(0, core.dayTotals(today).steps)
        assertTrue(core.stepMinutes(today, today).isEmpty())
        // ...and judged there, in the minutes they were taken in.
        eventually { (core.integrityReport(yesterday)["suspectSteps"] as Int) > 7_000 }
        @Suppress("UNCHECKED_CAST")
        val flags = core.integrityReport(yesterday)["flags"] as List<Map<String, Any?>>
        assertTrue(flags.any { it["type"] == IntegrityFlag.CADENCE && it["severity"] == "strong" })
        // The first sample closed the gap since 23:29 and was recovered, not
        // watched; every step after it is in the minute it was taken in.
        assertEquals(130, core.dayTotals(yesterday).recoveredSteps)
        assertEquals(7_670, core.stepMinutes(yesterday, yesterday).sumOf { it.totalSteps })
    }

    @Test
    fun theNotificationHidesTheCountOnALockedScreenByDefault() {
        val factory = com.steptrackerpro.service.NotificationFactory(context)
        val snapshot = core.displaySnapshot()
        val private = factory.build(snapshot, StepTrackerConfig().sanitised(), core.metrics)
        assertEquals(android.app.Notification.VISIBILITY_PRIVATE, private.visibility)
        val shown = private.publicVersion
        assertTrue(shown != null)
        val text = shown!!.extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString()
        assertFalse(text.any { it.isDigit() })

        val public = factory.build(
            snapshot, StepTrackerConfig(notificationLockScreen = "public").sanitised(), core.metrics
        )
        assertEquals(android.app.Notification.VISIBILITY_PUBLIC, public.visibility)
        assertTrue(public.publicVersion == null)
    }

    @Test
    fun theNotificationShowsDistanceInTheUnitConfigPicks() {
        val factory = com.steptrackerpro.service.NotificationFactory(context)
        val snapshot = core.displaySnapshot().copy(
            steps = 2_000, distance = 1_609.344, state = com.steptrackerpro.core.TrackingState.RUNNING
        )
        fun text(config: StepTrackerConfig) = factory.build(snapshot, config.sanitised(), core.metrics)
            .extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString()
        val oneMile = String.format(java.util.Locale.getDefault(), "%.2f", 1.0)
        val inKm = String.format(java.util.Locale.getDefault(), "%.2f", 1.609344)

        assertTrue(text(StepTrackerConfig()).startsWith("$inKm km"))
        assertTrue(text(StepTrackerConfig(notificationDistanceUnit = "mi")).startsWith("$oneMile mi"))
        // A template of the app's own gets the value and its label.
        assertEquals(
            "$oneMile mi",
            text(StepTrackerConfig(notificationDistanceUnit = "mi", notificationText = "{distance} {unit}"))
        )
    }

    @Test
    fun theNotificationFollowsAChangeOfLanguage() {
        val factory = com.steptrackerpro.service.NotificationFactory(context)
        val snapshot = core.displaySnapshot().copy(
            steps = 2_000, distance = 1_500.0, state = com.steptrackerpro.core.TrackingState.RUNNING
        )
        val config = StepTrackerConfig(notificationText = "{steps}|{distance}").sanitised()
        fun text() = factory.build(snapshot, config, core.metrics)
            .extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString()
        val before = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.GERMANY)
            assertEquals("2.000|1,50", text())
            // The user switches the phone to English with the service running:
            // the count follows, as the distance always did.
            java.util.Locale.setDefault(java.util.Locale.US)
            assertEquals("2,000|1.50", text())
        } finally {
            java.util.Locale.setDefault(before)
        }
    }

    @Test
    fun aDayEndedByASyncJobOrAReadTellsTheService() = runBlocking {
        // 900 steps yesterday and the phone still since: the service's
        // heartbeat has not ticked, and the first read of the night - a
        // sync job's - ends the day.
        core.state.activeDate = DateKeys.yesterday()
        core.state.stepsToday = 900
        var ended = 0
        core.onDayEnded = { ended++ }
        try {
            assertEquals(DateKeys.today(), core.liveToday().date)
            // The service hears of it, and redraws the shade on the new day.
            assertEquals(1, ended)
            core.liveToday()
            assertEquals(1, ended)
        } finally {
            core.onDayEnded = null
        }
    }

    @Test
    fun aBackgroundWriteThatFailsIsLoggedNotACrash() = runBlocking {
        // What a save throws on a full disk. Uncaught in the core's own
        // scope, it took the whole app down - this test process with it.
        core.scope.launch {
            throw android.database.sqlite.SQLiteFullException("database or disk is full")
        }.join()
        // Logged, and the rest of the core carries on.
        val now = System.currentTimeMillis()
        core.engine.onCounterSample(10_000f, now - 2_000L)
        core.engine.onCounterSample(10_050f, now - 1_000L)
        core.flush()
        assertTrue(core.engine.snapshot().steps >= 50)
        eventually { core.repository.getDay(DateKeys.today()).steps == core.engine.snapshot().steps }
    }

    @Test
    fun aHealthConnectReadThatCannotHappenThrowsRatherThanReturningNothing() = runBlocking {
        // No grants in this test app: before, this came back as an empty
        // list - a window nobody walked in - and readHealthConnectSteps()
        // resolved with no records.
        val end = java.time.Instant.now()
        val failed = try {
            core.healthConnect.readDailySteps(end.minusSeconds(86_400), end)
            false
        } catch (_: Exception) {
            true
        }
        assertTrue(failed)
    }

    @Test
    fun theStatusReportsGrantsTypeByType() = runBlocking {
        // No grants in this test app: nothing to read or write, each type reported.
        val status = core.healthConnect.status(core.permissionScope())
        assertEquals(false, status["canReadSteps"])
        assertEquals(emptyList<String>(), status["grantedReadTypes"])
        assertEquals(false, status["canWriteSteps"])
        assertEquals(emptyList<String>(), status["grantedWriteTypes"])
        assertFalse(core.healthConnect.canReadSteps())
    }

    @Test
    fun otherDevicesStepsAreShownOnTopAndKeptApartFromThisPhonesFigures() = runBlocking {
        val today = DateKeys.today()
        val yesterday = DateKeys.yesterday()
        val now = System.currentTimeMillis()
        core.engine.onCounterSample(20_000f, now - 60_000L)
        core.engine.onCounterSample(20_072f, now - 30_000L)
        val own = core.engine.snapshot().steps
        val events = java.util.concurrent.CopyOnWriteArrayList<Pair<String, Map<String, Any?>>>()
        val subscriber = com.steptrackerpro.util.StepEventBus.Subscriber { name, payload -> events += name to payload }
        com.steptrackerpro.util.StepEventBus.subscribe(subscriber)
        var redrawn = 0
        core.onShownChanged = { redrawn++ }
        try {
            core.setOtherDevicesSteps(today, 629)

            // On top of this phone's number, as the notification draws it.
            val shown = core.displaySnapshot()
            assertEquals(own + 629, shown.steps)
            assertEquals(629, shown.otherDevicesSteps)
            assertEquals(core.metrics.distance(own + 629), shown.distance, 0.01)
            // Told at once, with this phone's own resolution beside it.
            val changed = events.last { it.first == com.steptrackerpro.util.StepEventBus.Events.STEPS_CHANGED }.second
            assertEquals(own + 629, changed["steps"])
            assertEquals(629, changed["otherDevicesSteps"])
            assertEquals(own, (changed["stepSource"] as Map<*, *>)["steps"])
            assertEquals(1, redrawn)

            // Live: this phone keeps counting under it.
            core.engine.onCounterSample(20_100f, now - 1_000L)
            assertEquals(core.engine.snapshot().steps + 629, core.displaySnapshot().steps)
            val counted = core.engine.snapshot().steps

            // Never part of this phone's own figures, and apart in a snapshot.
            assertEquals(counted, core.resolveDay(today).totals.steps)
            assertEquals(counted, core.dayTotals(today).steps)
            val snapshot = core.verificationSnapshot(today)
            assertEquals(counted, snapshot["deviceSteps"])
            assertEquals(counted, (snapshot["resolved"] as Map<*, *>)["steps"])
            assertEquals(629, snapshot["otherDevicesSteps"])
            core.flush()
            eventually { core.repository.getDay(today).steps == counted }

            // Another day's is kept for its snapshot and never shows today.
            core.setOtherDevicesSteps(yesterday, 4_000)
            assertEquals(counted + 629, core.displaySnapshot().steps)
            assertEquals(4_000, core.verificationSnapshot(yesterday)["otherDevicesSteps"])
            assertEquals(1, redrawn)
            // It outlives the process: the service's next start shows it.
            assertEquals(mapOf(yesterday to 4_000, today to 629), core.state.otherDevicesSteps)

            // Zero clears it.
            core.setOtherDevicesSteps(today, 0)
            assertEquals(counted, core.displaySnapshot().steps)
            assertEquals(0, core.displaySnapshot().otherDevicesSteps)
            assertEquals(0, core.verificationSnapshot(today)["otherDevicesSteps"])
        } finally {
            com.steptrackerpro.util.StepEventBus.unsubscribe(subscriber)
            core.onShownChanged = null
            core.setOtherDevicesSteps(today, 0)
            core.setOtherDevicesSteps(yesterday, 0)
        }
    }

    @Test
    fun otherDevicesStepsCountTowardsTheDailyGoal() = runBlocking {
        val today = DateKeys.today()
        val now = System.currentTimeMillis()
        core.engine.onCounterSample(30_000f, now - 60_000L)
        core.engine.onCounterSample(30_072f, now - 30_000L)
        val own = core.engine.snapshot().steps
        val goal = own + 500
        core.updateConfig(core.config().copy(dailyGoal = goal))
        core.goals.reset()
        val reached = java.util.concurrent.CopyOnWriteArrayList<Map<String, Any?>>()
        val subscriber = com.steptrackerpro.util.StepEventBus.Subscriber { name, payload ->
            if (name == com.steptrackerpro.util.StepEventBus.Events.GOAL_REACHED) reached += payload
        }
        com.steptrackerpro.util.StepEventBus.subscribe(subscriber)
        try {
            core.setOtherDevicesSteps(today, 400)
            assertTrue(reached.isEmpty())
            assertFalse(core.displaySnapshot().goalReached)
            // The other phone's walk takes the day past the goal, with no
            // step on this one.
            core.setOtherDevicesSteps(today, 600)
            assertEquals(1, reached.size)
            assertEquals("daily", reached[0]["type"])
            assertEquals(goal, reached[0]["goal"])
            assertEquals(own + 600, reached[0]["steps"])
            assertTrue(core.displaySnapshot().goalReached)
            // Once a day, however often it is set again.
            core.setOtherDevicesSteps(today, 700)
            assertEquals(1, reached.size)
        } finally {
            com.steptrackerpro.util.StepEventBus.unsubscribe(subscriber)
            core.setOtherDevicesSteps(today, 0)
            core.goals.reset()
        }
    }

    @Test
    fun resetTodayAndClearHistoryForgetOtherDevicesSteps() = runBlocking {
        val today = DateKeys.today()
        val yesterday = DateKeys.yesterday()
        try {
            core.setOtherDevicesSteps(today, 629)
            core.setOtherDevicesSteps(yesterday, 4_000)

            // A reset day starts from nothing - today's figure goes with it.
            core.resetToday()
            assertEquals(0, core.otherDevicesSteps(today))
            assertEquals(0, core.displaySnapshot().otherDevicesSteps)
            assertEquals(4_000, core.otherDevicesSteps(yesterday))

            // Another account takes the phone: none of the last one's figures stay.
            core.setOtherDevicesSteps(today, 300)
            core.clearHistory()
            assertEquals(0, core.otherDevicesSteps(today))
            assertEquals(0, core.otherDevicesSteps(yesterday))
            assertEquals(emptyMap<String, Int>(), core.state.otherDevicesSteps)
            assertEquals(core.engine.snapshot().steps, core.displaySnapshot().steps)
        } finally {
            core.setOtherDevicesSteps(today, 0)
            core.setOtherDevicesSteps(yesterday, 0)
        }
    }

    @Test
    fun countFromStartsTodayOverAndIsSignedIntoTheSnapshot() = runBlocking {
        val today = DateKeys.today()
        val now = System.currentTimeMillis()
        core.engine.onCounterSample(40_000f, now - 60_000L)
        core.engine.onCounterSample(40_300f, now - 30_000L)
        assertTrue(core.engine.snapshot().steps > 0)
        val at = now - 10_000L
        try {
            core.setCountFrom(at)

            // This phone cannot tell its steps before [at] from the rest:
            // today starts over, stored as such.
            assertEquals(0, core.displaySnapshot().steps)
            assertEquals(0, core.dayTotals(today).steps)
            eventually { core.repository.getDay(today).steps == 0 }
            // The first sample after drops what the counter moved before it,
            // and counting carries on from there.
            core.engine.onCounterSample(40_320f, now + 1_000L)
            assertEquals(0, core.engine.snapshot().steps)
            core.engine.onCounterSample(40_350f, now + 2_000L)
            assertEquals(30, core.engine.snapshot().steps)

            val snapshot = core.verificationSnapshot(today)
            assertEquals(at, snapshot["countFrom"])
            assertEquals(30, snapshot["deviceSteps"])
            assertTrue((snapshot["coverageStartAt"] as Long) >= at)
            val logged = core.integrity.report(today)["events"].let { list ->
                @Suppress("UNCHECKED_CAST")
                (list as List<Map<String, Any?>>).filter { it["type"] == IntegrityEvent.COUNT_FROM }
            }
            assertEquals(true, (logged.last()["detail"] as Map<*, *>)["restartedToday"])

            // The same instant again - an app setting it on every launch -
            // changes nothing; nor does an earlier one, which this phone
            // could not give back what it dropped for.
            core.setCountFrom(at)
            assertEquals(30, core.engine.snapshot().steps)
            core.setCountFrom(at - 3_600_000L)
            assertEquals(30, core.engine.snapshot().steps)
            assertEquals(at - 3_600_000L, core.verificationSnapshot(today)["countFrom"])

            // Cleared: counted from the start again, and the snapshot says so.
            core.setCountFrom(0L)
            assertEquals(null, core.verificationSnapshot(today)["countFrom"])
            assertEquals(30, core.engine.snapshot().steps)
        } finally {
            core.setCountFrom(0L)
        }
    }

    @Test
    fun withDetectionOffNothingIsRecordedOrChanged() = runBlocking {
        core.updateConfig(StepTrackerConfig())
        val today = DateKeys.today()
        val now = System.currentTimeMillis()
        core.engine.onCounterSample(5_000f, now - 60_000L)
        core.engine.onCounterSample(5_300f, now - 1_000L)
        core.integrity.flush()
        assertTrue(core.repository.minutes(today, today).isEmpty())
        val report = core.integrity.report(today)
        assertEquals(false, report["enabled"])
        assertEquals(0, report["suspectSteps"])
        assertEquals(core.engine.snapshot().steps, core.resolveDay(today).totals.steps)
    }

    /**
     * The motion gate through the real core, engine and database: a ride
     * Activity Recognition reports is held, the walk away from it comes
     * back when "walking" arrives, and the minutes say the same thing the
     * total does.
     */
    @Test
    fun aRideIsHeldAndTheWalkAwayFromItIsGivenBack() = runBlocking {
        val today = DateKeys.today()
        val now = System.currentTimeMillis()
        val start = now - 20 * 60_000L
        assumeTrue(DateKeys.of(start) == today)
        core.updateConfig(
            StepTrackerConfig(
                fraudDetectionEnabled = true, fraudActivityRecognition = true, motionGateEnabled = true
            )
        )
        assertFalse(core.motionWitnessWanted())

        // An install's first reading is credited in one go, by how long the
        // phone has been up; everything below is measured from there.
        var raw = 1_000f
        core.engine.onCounterSample(raw, start)
        val before = core.engine.snapshot().steps
        // A hundred steps of walking.
        raw += 100f
        core.engine.onCounterSample(raw, start + 40_000L)
        assertEquals(0, core.engine.snapshot().gatedSteps)

        // On the bus: Activity Recognition says so, and the accelerometer
        // is wanted for as long as it does.
        core.onActivityEvents(listOf(ActivityEvent(ActivityState.IN_VEHICLE, true, start + 120_000L)))
        assertTrue(core.motionWitnessWanted())
        raw += 4f
        core.engine.onCounterSample(raw, start + 300_000L)
        raw += 4f
        core.engine.onCounterSample(raw, start + 500_000L)
        assertEquals(8, core.engine.snapshot().gatedSteps)

        // Off the bus and walking: sixty steps before anyone says so.
        for (i in 1..6) {
            raw += 10f
            core.engine.onCounterSample(raw, start + 700_000L + i * 6_000L)
        }
        assertEquals(68, core.engine.snapshot().gatedSteps)
        assertEquals(before + 100, core.resolveDay(today).totals.steps)

        // "Left the vehicle, entered walking", a minute late as it is.
        val told = start + 745_000L
        core.onActivityEvents(
            listOf(
                ActivityEvent(ActivityState.IN_VEHICLE, false, told),
                ActivityEvent(ActivityState.WALKING, true, told)
            )
        )
        assertFalse(core.motionWitnessWanted())
        // The walk is back; the bus's eight are not.
        val live = core.engine.snapshot()
        assertEquals(before + 168, live.steps)
        assertEquals(8, live.gatedSteps)
        assertEquals(before + 160, core.resolveDay(today).totals.steps)
        // And storage agrees, though it once held sixty-eight.
        eventually { core.resolveDay(today).totals.gatedSteps == 8 }
        eventually { (core.history(today, today).singleOrNull()?.steps ?: 0) == before + 160 }

        // The minutes hold what was counted as steps - the first walk and
        // the one given back - and none of it is tagged as a vehicle's,
        // which would flag it as the very thing it was cleared of.
        val minutes = core.stepMinutes(today, today)
        assertEquals(160, minutes.sumOf { it.totalSteps })
        assertEquals(0, minutes.sumOf { it.vehicleSteps })

        @Suppress("UNCHECKED_CAST")
        val gate = core.integrityReport(today)["motionGate"] as Map<String, Any?>
        assertEquals(true, gate["enabled"])
        assertEquals(false, gate["holding"])
        assertEquals(8, gate["gatedSteps"])
        @Suppress("UNCHECKED_CAST")
        val recognition = gate["activityRecognition"] as Map<String, Any?>
        // This package's own test APK ships no Play Services.
        assertEquals(false, recognition["available"])
        assertEquals("walking", recognition["activity"])

        // The log says what was held, and what was given back and why.
        @Suppress("UNCHECKED_CAST")
        val events = (core.integrityReport(today)["events"] as List<Map<String, Any?>>)
            .filter { it["type"] == IntegrityEvent.MOTION_GATE }
            .map { it["detail"] as Map<String, Any?> }
        assertTrue("$events", events.any { it["holding"] == true && it["reason"] == "in_vehicle" })
        assertTrue("$events", events.any { it["released"] == 60 && it["reason"] == "on_foot" })
        assertTrue("$events", events.any { it["holding"] == false && it["reason"] == "walking" })
    }

    @Test
    fun theGateHoldsNothingWithoutActivityRecognitionAndTagsNothingItWasNotAskedTo() = runBlocking {
        val today = DateKeys.today()
        val now = System.currentTimeMillis()
        val start = now - 20 * 60_000L
        assumeTrue(DateKeys.of(start) == today)
        // The gate alone: integrity checks on, their activity tags not asked for.
        core.updateConfig(StepTrackerConfig(fraudDetectionEnabled = true, motionGateEnabled = true))

        // No report of a vehicle, so every step counts, however it arrives.
        var raw = 1_000f
        core.engine.onCounterSample(raw, start)
        val before = core.engine.snapshot().steps
        for (i in 1..10) {
            raw += 7f
            core.engine.onCounterSample(raw, start + i * 20_000L)
        }
        assertEquals(0, core.engine.snapshot().gatedSteps)
        assertEquals(before + 70, core.resolveDay(today).totals.steps)

        // "Still" arrives - Activity Recognition is running for the gate -
        // and the steps that follow are not tagged with it: the app did
        // not ask for those findings.
        core.onActivityEvents(listOf(ActivityEvent(ActivityState.STILL, true, start + 300_000L)))
        raw += 12f
        core.engine.onCounterSample(raw, start + 320_000L)
        val minutes = core.stepMinutes(today, today)
        assertEquals(82, minutes.sumOf { it.totalSteps })
        assertEquals(0, minutes.sumOf { it.stillSteps })

        // Turning the gate off mid-ride lets go of the ride, with no
        // service there to be told.
        core.onActivityEvents(listOf(ActivityEvent(ActivityState.IN_VEHICLE, true, start + 400_000L)))
        assertTrue(core.motionWitnessWanted())
        raw += 3f
        core.engine.onCounterSample(raw, start + 410_000L)
        assertEquals(3, core.engine.snapshot().gatedSteps)
        core.updateConfig(StepTrackerConfig(fraudDetectionEnabled = true, motionGateEnabled = false))
        assertFalse(core.motionWitnessWanted())
        raw += 5f
        core.engine.onCounterSample(raw, start + 420_000L)
        assertEquals(3, core.engine.snapshot().gatedSteps)
        // And turning it on in the middle of one picks the ride up: it is
        // still what Activity Recognition last said.
        core.updateConfig(StepTrackerConfig(fraudDetectionEnabled = true, motionGateEnabled = true))
        assertTrue(core.motionWitnessWanted())
    }

    @Test
    fun aRideAndActivityRecognitionsWordAreKeptForTheNextProcess() = runBlocking {
        val prefs = context.getSharedPreferences(StepTrackerCore.GATE_PREFS_NAME, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        core.updateConfig(StepTrackerConfig(fraudDetectionEnabled = true, motionGateEnabled = true))
        core.onActivityEvents(listOf(ActivityEvent(ActivityState.IN_VEHICLE, true, now - 60_000L)))
        // What a new process reads back: the ride, and what was last said.
        val saved = org.json.JSONObject(prefs.getString("saved", null)!!)
        assertEquals(now - 60_000L, saved.getLong("vehicleSince"))
        assertEquals("in_vehicle", saved.getString("carried"))
        assertEquals("in_vehicle", prefs.getString("activity", null))
        // Stopping Activity Recognition forgets both: nothing it said holds.
        core.onActivityStopped()
        assertFalse(prefs.contains("saved"))
        assertFalse(prefs.contains("activity"))
    }

    @Test
    fun aNewProcessPicksTheRideUpOnlyWhileTheRegistrationStands() = runBlocking {
        val prefs = context.getSharedPreferences(StepTrackerCore.GATE_PREFS_NAME, Context.MODE_PRIVATE)
        val today = DateKeys.today()
        val now = System.currentTimeMillis()
        val survives = core.activityRegistrationSurvives
        @Suppress("UNCHECKED_CAST")
        suspend fun lastSaid() = ((core.integrityReport(today)["motionGate"] as Map<String, Any?>)["activityRecognition"]
            as Map<String, Any?>)["activity"]
        try {
            core.updateConfig(StepTrackerConfig(fraudDetectionEnabled = true, motionGateEnabled = true))
            core.onActivityEvents(listOf(ActivityEvent(ActivityState.IN_VEHICLE, true, now - 60_000L)))
            assertTrue(core.motionGateHolding())

            // Killed and started again, Play Services still holding the
            // request: the ride goes on, though nothing new was reported.
            core.activityRegistrationSurvives = { true }
            core.restartGateForTest()
            assertTrue(core.motionGateHolding())
            assertTrue(core.motionWitnessWanted())
            assertEquals("in_vehicle", lastSaid())

            // A reboot or a force stop took the request with it: nothing
            // would ever have said the ride was over, so it is not believed.
            core.activityRegistrationSurvives = { false }
            core.restartGateForTest()
            assertFalse(core.motionGateHolding())
            assertFalse(core.motionWitnessWanted())
            assertEquals("unknown", lastSaid())
            assertFalse(prefs.contains("saved"))
            assertFalse(prefs.contains("activity"))
        } finally {
            core.activityRegistrationSurvives = survives
        }
    }

    @Test
    fun aWalkInARideIsCountedAsWalkedAndARideTheGateEndedStaysEnded() = runBlocking {
        val prefs = context.getSharedPreferences(StepTrackerCore.GATE_PREFS_NAME, Context.MODE_PRIVATE)
        val today = DateKeys.today()
        val now = System.currentTimeMillis()
        val start = now - 10 * 60_000L
        assumeTrue(DateKeys.of(start) == today)
        val survives = core.activityRegistrationSurvives
        fun stride(t: Double) = 1.3 * kotlin.math.sin(2 * Math.PI * 0.85 * t) +
            1.0 * kotlin.math.sin(2 * Math.PI * 1.7 * t) + 0.6 * kotlin.math.sin(2 * Math.PI * 3.4 * t)
        /** Walking, as the accelerometer feels it, from [fromMs] for [seconds]. */
        fun walk(fromMs: Long, seconds: Int) {
            for (i in 0 until seconds * 25) {
                core.onMotionSample(0f, 0f, (9.81 + stride(i / 25.0)).toFloat(), fromMs + i * 40L)
            }
        }
        try {
            core.updateConfig(
                StepTrackerConfig(
                    fraudDetectionEnabled = true, fraudActivityRecognition = true, motionGateEnabled = true
                )
            )
            var raw = 1_000f
            core.engine.onCounterSample(raw, start)
            val before = core.engine.snapshot().steps

            // On a train: its own four "steps" are held.
            core.onActivityEvents(listOf(ActivityEvent(ActivityState.IN_VEHICLE, true, start + 30_000L)))
            raw += 4f
            core.engine.onCounterSample(raw, start + 40_000L)
            assertEquals(4, core.engine.snapshot().gatedSteps)

            // A walk down it. Activity Recognition says nothing: the
            // accelerometer confirms it, and holding pauses - the ride goes on.
            val walkFrom = start + 120_000L
            walk(walkFrom, 40)
            assertFalse(core.motionGateHolding())
            assertTrue(core.motionWitnessWanted())
            raw += 30f
            core.engine.onCounterSample(raw, walkFrom + 41_000L)
            assertEquals(4, core.engine.snapshot().gatedSteps)
            assertEquals(before + 34, core.engine.snapshot().steps)
            // Counted, and not as a vehicle's: Activity Recognition still
            // says "in a vehicle", and tagged with that the walk would be
            // flagged as the very thing it was cleared of.
            val minutes = core.stepMinutes(today, today)
            assertEquals(30, minutes.sumOf { it.totalSteps })
            assertEquals(0, minutes.sumOf { it.vehicleSteps })

            // Three minutes of it and nobody has said the ride is over: it
            // is, and the report that would have said so was missed.
            walk(walkFrom + 40_000L, 180)
            assertFalse(core.motionWitnessWanted())
            @Suppress("UNCHECKED_CAST")
            suspend fun events() = (core.integrityReport(today)["events"] as List<Map<String, Any?>>)
                .filter { it["type"] == IntegrityEvent.MOTION_GATE }
                .map { it["detail"] as Map<String, Any?> }
            core.integrity.flush()
            eventually { events().any { it["holding"] == false && it["reason"] == "walked_away" } }
            assertTrue("${events()}", events().any { it["holding"] == false && it["reason"] == "walking" })
            assertFalse(prefs.contains("saved"))

            // A new process does not begin it again because Activity
            // Recognition's last word was "in a vehicle".
            assertEquals("in_vehicle", prefs.getString("activity", null))
            core.activityRegistrationSurvives = { true }
            core.restartGateForTest()
            assertFalse(core.motionWitnessWanted())
            raw += 10f
            core.engine.onCounterSample(raw, walkFrom + 230_000L)
            assertEquals(4, core.engine.snapshot().gatedSteps)
            assertEquals(before + 44, core.engine.snapshot().steps)
        } finally {
            core.activityRegistrationSurvives = survives
        }
    }

    @Test
    fun theGateBeingOnIsLoggedWhenItChangesNotWheneverItIsBuilt() = runBlocking {
        val today = DateKeys.today()
        core.updateConfig(StepTrackerConfig(fraudDetectionEnabled = true, motionGateEnabled = false))
        // The log outlives clearHistory(): only what this test caused counts.
        val since = System.currentTimeMillis()
        core.updateConfig(StepTrackerConfig(fraudDetectionEnabled = true, motionGateEnabled = true))
        // A config change about something else, and the gate asked again.
        core.updateConfig(StepTrackerConfig(fraudDetectionEnabled = true, motionGateEnabled = true, dailyGoal = 9_000))
        core.syncMotionGate()
        core.integrity.flush()
        eventually {
            @Suppress("UNCHECKED_CAST")
            val events = (core.integrityReport(today)["events"] as List<Map<String, Any?>>)
                .filter { it["type"] == IntegrityEvent.MOTION_GATE && (it["at"] as Long) >= since && (it["detail"] as Map<*, *>).containsKey("enabled") }
            events.isNotEmpty() && (events.last()["detail"] as Map<*, *>)["enabled"] == true
        }
        @Suppress("UNCHECKED_CAST")
        val enabled = (core.integrityReport(today)["events"] as List<Map<String, Any?>>)
            .filter { it["type"] == IntegrityEvent.MOTION_GATE && (it["at"] as Long) >= since && (it["detail"] as Map<*, *>)["enabled"] == true }
        assertEquals(1, enabled.size)
    }

    /** The day's minutes, recovered and gated steps against its count: equal when nothing is missing. */
    private suspend fun minutesAndCount(date: String): Pair<Int, Int> {
        val day = core.engine.snapshot()
        val held = core.repository.minutes(date, date).sumOf { it.totalSteps }
        return held + day.recoveredSteps + day.gatedSteps to day.steps
    }

    /** A walk of [samples] readings, five steps three seconds apart, from [from]; returns the last reading. */
    private fun walk(raw: Float, from: Long, samples: Int): Float {
        var reading = raw
        for (i in 1..samples) {
            reading += 5f
            core.engine.onCounterSample(reading, from + i * 3_000L)
        }
        return reading
    }

    @Test
    fun minutesAProcessDeathLostArePutBackUntimed() = runBlocking {
        val today = DateKeys.today()
        val start = (System.currentTimeMillis() - 20 * 60_000L) / 60_000L * 60_000L
        assumeTrue(DateKeys.of(start) == today)

        var raw = 1_000f
        core.engine.onCounterSample(raw, start - 1_000L)
        raw = walk(raw, start, 20)
        // A lump after more than a minute of silence: parked untimed.
        raw += 95f
        core.engine.onCounterSample(raw, start + 3 * 60_000L)
        core.integrity.flush()
        val (held, counted) = minutesAndCount(today)
        assertEquals(counted, held)

        // Seven more steps, then the process dies before the commit that
        // would have written their minutes: the count kept them.
        raw = walk(raw, start + 3 * 60_000L, 1) + 2f
        core.engine.onCounterSample(raw, start + 3 * 60_000L + 4_000L)
        core.integrity.timeline.clear()
        val (short, total) = minutesAndCount(today)
        assertEquals(7, total - short)

        val restart = start + 10 * 60_000L + 30_000L
        assertEquals(7, core.reconcileMinutes(core.engine.snapshot(), restart))
        val (after, count) = minutesAndCount(today)
        assertEquals(count, after)
        val parked = core.repository.minutes(today, today).single { it.minuteStart == start + 10 * 60_000L }
        assertEquals(0, parked.steps)
        assertEquals(7, parked.untimedSteps)

        // Squared once: a second look finds nothing missing.
        assertEquals(0, core.reconcileMinutes(core.engine.snapshot(), restart))
        assertEquals(count, minutesAndCount(today).first)
    }

    @Test
    fun stepsStillInMemoryAreWrittenNotTakenForMissing() = runBlocking {
        val today = DateKeys.today()
        val start = (System.currentTimeMillis() - 20 * 60_000L) / 60_000L * 60_000L
        assumeTrue(DateKeys.of(start) == today)

        var raw = 1_000f
        core.engine.onCounterSample(raw, start - 1_000L)
        raw = walk(raw, start, 10)
        core.integrity.flush()
        // Counted by this process and not committed yet.
        walk(raw, start + 60_000L, 3)

        assertEquals(0, core.reconcileMinutes(core.engine.snapshot()))
        val (held, counted) = minutesAndCount(today)
        assertEquals(counted, held)
    }

    @Test
    fun aDayWhoseMinutesAreShortOnPurposeIsLeftAlone() = runBlocking {
        val today = DateKeys.today()
        val start = (System.currentTimeMillis() - 20 * 60_000L) / 60_000L * 60_000L
        assumeTrue(DateKeys.of(start) == today)

        // Counted with detection off: no minutes, on purpose.
        core.updateConfig(StepTrackerConfig(fraudDetectionEnabled = false))
        var raw = 1_000f
        core.engine.onCounterSample(raw, start - 1_000L)
        raw = walk(raw, start, 10)
        core.updateConfig(StepTrackerConfig(fraudDetectionEnabled = true))
        assertEquals(today, core.state.minutesPartialDate)
        walk(raw, start + 60_000L, 4)
        core.integrity.flush()

        assertEquals(0, core.reconcileMinutes(core.engine.snapshot()))
        val (held, counted) = minutesAndCount(today)
        assertEquals(50, counted - held)
    }
}
