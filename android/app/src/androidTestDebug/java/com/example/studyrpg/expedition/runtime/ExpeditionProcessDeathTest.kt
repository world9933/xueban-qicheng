package com.example.studyrpg.expedition.runtime

import android.graphics.Bitmap
import android.os.Process
import android.os.SystemClock
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.studyrpg.expedition.core.*
import com.example.studyrpg.expedition.ui.ExpeditionHardwareScreen
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicBoolean

/** Opt-in two-process fault test. The host must run the two methods separately with the same UUID.
 * The first method must crash by killing only its own process; an ordinary OK is not a passing result.
 * All authority and evidence are confined to a new UUID directory, without opening any profile DB. */
@RunWith(AndroidJUnit4::class)
class ExpeditionProcessDeathTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    private fun runId(): String {
        val supplied = InstrumentationRegistry.getArguments().getString("expeditionProcessDeathId")
        assumeTrue("Destructive fault test requires explicit expeditionProcessDeathId=UUID", !supplied.isNullOrBlank())
        val canonical = UUID.fromString(requireNotNull(supplied)).toString()
        require(canonical.equals(supplied, ignoreCase = true)) { "expeditionProcessDeathId must be a canonical UUID" }
        return canonical
    }
    private fun directory(id: String): File = File(context.filesDir, "qa-expedition-processdeath-$id").canonicalFile.also {
        check(it.parentFile == context.filesDir.canonicalFile)
    }
    private fun external(id: String, suffix: String): File = File(context.getExternalFilesDir(null), "qa/process-death-$id-$suffix").also {
        check(it.parentFile!!.isDirectory || it.parentFile!!.mkdirs())
    }
    private fun durableText(file: File, text: String) {
        FileOutputStream(file).use { stream -> stream.write(text.toByteArray(Charsets.UTF_8)); stream.flush(); stream.fd.sync() }
    }
    private fun report(directory: File, id: String, name: String, value: JsonObject) {
        val text = expeditionJson.encodeToString(value)
        durableText(File(directory, "$name.json"), text)
        durableText(external(id, "$name.json"), text)
    }
    private fun recordFailure(directory: File, id: String, error: Throwable) {
        runCatching { report(directory, id, "failed", buildJsonObject {
            put("status", "failed"); put("pid", Process.myPid()); put("elapsedNanos", SystemClock.elapsedRealtimeNanos())
            put("error", "${error.javaClass.name}: ${error.message}")
        }) }
    }
    private fun content(): ExpeditionContent = context.assets.open(ExpeditionContent.ASSET_PATH).bufferedReader().use { ExpeditionContent.parse(it.readText()) }

    /** Frame callbacks alone can precede Surface presentation. Inspect actual screen pixels before
     * saving evidence, strictly outside the completion-to-kill interval. The central upper region
     * excludes system bars, and the production Canvas background must occupy more than 500 pixels. */
    private fun awaitHardwarePixelsAndSave(directory: File, id: String, name: String) {
        val started = SystemClock.elapsedRealtime()
        val deadline = started + 5_000
        var mostMatched = 0
        while (SystemClock.elapsedRealtime() < deadline) {
            val screenshot = instrumentation.uiAutomation.takeScreenshot()
            if (screenshot != null) {
                try {
                    val left = screenshot.width / 20
                    val top = screenshot.height / 10
                    val width = screenshot.width - left * 2
                    val height = screenshot.height * 2 / 3 - top
                    check(width > 0 && height > 0)
                    val pixels = IntArray(width * height)
                    screenshot.getPixels(pixels, 0, width, left, top, width, height)
                    val matched = pixels.count { pixel ->
                        ((pixel ushr 16) and 0xff) in 0x0f..0x11 &&
                            ((pixel ushr 8) and 0xff) in 0x22..0x24 &&
                            (pixel and 0xff) in 0x28..0x2a
                    }
                    mostMatched = maxOf(mostMatched, matched)
                    if (matched > 500 && SystemClock.elapsedRealtime() < deadline) {
                        FileOutputStream(external(id, "$name.png")).use { output ->
                            check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, output))
                            output.flush(); output.fd.sync()
                        }
                        report(directory, id, "$name-render", buildJsonObject {
                            put("status", "rendered"); put("pid", Process.myPid())
                            put("canvasBackground", "#102329"); put("channelTolerance", 1)
                            put("matchedPixels", matched); put("minimumExclusive", 500)
                            put("regionLeft", left); put("regionTop", top)
                            put("regionWidth", width); put("regionHeight", height)
                            put("screenWidth", screenshot.width); put("screenHeight", screenshot.height)
                            put("waitMillis", SystemClock.elapsedRealtime() - started)
                            put("screenshot", "process-death-$id-$name.png")
                        })
                        return
                    }
                } finally { screenshot.recycle() }
            }
            Thread.sleep(minOf(50, (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0)))
        }
        error("Hardware pixels did not present within 5000ms for $name; matched at most $mostMatched Canvas background pixels")
    }

    /** Routes real accessibility ACTION_CLICK through the production screen's K2 semantics.
     * The explicit fallback invokes the same callback supplied to that screen and is reported. */
    private fun clickK2(scenario: ActivityScenario<ComponentActivity>, input: (GameButton, ButtonPhase) -> Unit,
                        route: AtomicReference<String>) {
        fun find(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (node.isVisibleToUser && node.isClickable && node.contentDescription?.toString()?.startsWith("K2 ") == true) return node
            for (index in 0 until node.childCount) find(node.getChild(index))?.let { return it }
            return null
        }
        val deadline = SystemClock.elapsedRealtime() + 5_000
        while (SystemClock.elapsedRealtime() < deadline) {
            val button = find(instrumentation.uiAutomation.rootInActiveWindow)
            if (button != null) {
                route.set("accessibility_ACTION_CLICK")
                if (button.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
            }
            Thread.sleep(25)
        }
        route.set("same_screen_onInput_fallback")
        scenario.onActivity { input(GameButton.K2, ButtonPhase.DOWN); input(GameButton.K2, ButtonPhase.UP) }
    }

    @Test fun prepareCompletionThenKillOwnProcess() {
        val id = runId()
        val directory = directory(id)
        check(!directory.exists()) { "Use a fresh UUID; existing fault evidence is never overwritten" }
        check(directory.mkdirs())
        var scenario: ActivityScenario<ComponentActivity>? = null
        try {
            val content = content()
            val backing = AtomicExpeditionStore(File(directory, "device"))
            val committedAt = AtomicLong(0)
            var previouslyCompleted = false
            val observedStore = object : ExpeditionStateStore {
                override fun read() = backing.read()
                override fun write(state: ExpeditionDeviceState) {
                    backing.write(state)
                    val completed = state.snapshot.active?.wiring?.completed == true
                    if (completed && !previouslyCompleted) committedAt.set(SystemClock.elapsedRealtimeNanos())
                    previouslyCompleted = completed
                }
            }
            // Retained legacy-map recovery is an explicit upgrade fixture, not a V4 gameplay walkthrough.
            backing.write(legacyCompletionFixture(content, "process-death-$id"))
            val device = ExpeditionDevice(content, observedStore, AndroidExpeditionClock(), "expedition-simulator", "process-death-$id")
            prepareOneRotationRemaining(device)
            check(committedAt.get() == 0L)
            durableText(File(directory, "prepared-state.json"), device.exportBackup())
            durableText(File(directory, "fixture.json"), "{\"purpose\":\"completion animation process-death fault\",\"focusSeedSeconds\":1200,\"normalSpeedEvidence\":false}")

            val rendered = mutableStateOf(device.state.snapshot)
            val stable = CountDownLatch(1)
            val failed = CountDownLatch(1)
            val failure = AtomicReference<Throwable?>(null)
            val initialFrames = AtomicReference<List<Long>>(emptyList())
            val route = AtomicReference("not_triggered")
            val completionAction = AtomicReference<ExpeditionAction?>(null)
            val expectedSha = AtomicReference("")
            val publishedAt = AtomicLong(0)
            val composedAt = AtomicLong(0)
            val completedTree = AtomicBoolean(false)
            val completionDrawSystemNanos = mutableListOf<Long>()
            val completionDrawTimes = mutableListOf<Long>()
            val measurementFinished = AtomicBoolean(false)
            fun failAsynchronously(error: Throwable) {
                failure.compareAndSet(null, error)
                recordFailure(directory, id, error)
                failed.countDown()
            }
            val input: (GameButton, ButtonPhase) -> Unit = { button, phase ->
                try {
                    val eventMillis = SystemClock.elapsedRealtime()
                    val reduction = requireNotNull(device.input(button, phase, eventMillis))
                    if ("MODULE_INSTALLED" in reduction.effects) {
                        check(button == GameButton.K2 && phase == ButtonPhase.UP)
                        check(stable.count == 0L && completionAction.get() == null)
                        val snapshot = device.durableState().snapshot
                        val action = ExpeditionAction(reduction.result.actionId, reduction.result.localActionSeq,
                            snapshot.worldId, snapshot.worldEpoch, ExpeditionActionKind.INPUT, button = button,
                            buttonPhase = phase, monotonicMillis = eventMillis)
                        completionAction.set(action)
                        val expected = device.exportBackup()
                        expectedSha.set(expeditionSha(expected.toByteArray(Charsets.UTF_8)))
                        durableText(File(directory, "expected-state.json"), expected)
                        durableText(File(directory, "completion-action.json"), expeditionJson.encodeToString(action))
                    }
                    rendered.value = device.state.snapshot
                    if (device.state.snapshot.active?.wiring?.completed == true) publishedAt.compareAndSet(0, SystemClock.elapsedRealtimeNanos())
                } catch (error: Throwable) { failAsynchronously(error) }
            }
            scenario = ActivityScenario.launch(ComponentActivity::class.java)
            scenario.onActivity { activity ->
                // Register before input. Observe real view traversals of the already-composed completed tree,
                // rather than starting a new coroutine and waiting two *additional* vsync callbacks afterwards.
                // post() runs after the traversal that notified OnDraw; no test clock or synthetic frames are used.
                activity.window.decorView.viewTreeObserver.addOnDrawListener(ViewTreeObserver.OnDrawListener {
                    if (completedTree.get() && !measurementFinished.get()) {
                        // Each callback is one actual View draw traversal. System.nanoTime is sampled here;
                        // these are draw-observation timestamps, not fabricated or predicted vsync timestamps.
                        completionDrawSystemNanos += System.nanoTime()
                        completionDrawTimes += SystemClock.elapsedRealtimeNanos()
                        if (completionDrawSystemNanos.size == 2 && measurementFinished.compareAndSet(false, true)) {
                            activity.window.decorView.post {
                                try {
                                    val first = completionDrawSystemNanos[0]; val second = completionDrawSystemNanos[1]
                                    val observed = SystemClock.elapsedRealtimeNanos()
                                    val committed = committedAt.get()
                                    check(stable.count == 0L && completionAction.get() != null)
                                    check(committed > 0 && second > first)
                                    check(observed - committed in 0L until 250_000_000L) {
                                        "Two actual completed View draws missed <250ms: publish=${(publishedAt.get()-committed)/1_000_000}ms, " +
                                            "compose=${(composedAt.get()-committed)/1_000_000}ms, draws=${completionDrawTimes.map { (it-committed)/1_000_000 }}, observed=${(observed-committed)/1_000_000}ms"
                                    }
                                    val killRequest = SystemClock.elapsedRealtimeNanos()
                                    report(directory, id, "armed", buildJsonObject {
                                        put("status", "armed"); put("runId", id); put("pid", Process.myPid())
                                        put("commitElapsedNanos", committed); put("observedElapsedNanos", observed)
                                        put("publishedElapsedNanos", publishedAt.get()); put("composedElapsedNanos", composedAt.get())
                                        put("killRequestElapsedNanos", killRequest)
                                        put("drawSystemNanos", JsonArray(completionDrawSystemNanos.map { JsonPrimitive(it) }))
                                        put("drawElapsedNanos", JsonArray(completionDrawTimes.map { JsonPrimitive(it) }))
                                        put("initialFrameTimesNanos", JsonArray(initialFrames.get().map { JsonPrimitive(it) }))
                                        put("expectedSha", expectedSha.get()); put("operationId", completionAction.get()!!.actionId)
                                        put("inputRoute", route.get()); put("drawClock", "System.nanoTime sampled inside actual ViewTreeObserver.OnDraw callbacks; post-traversal observation; no ComposeTestRule")
                                        put("animationWindowMillis", 300); put("focusSeedSeconds", 1200)
                                    })
                                    // Both evidence files are fsynced before the final real-time guard.
                                    check(SystemClock.elapsedRealtimeNanos() - committed < 300_000_000L) { "Fsync exceeded the real 300ms completion animation window; not killing" }
                                    Process.killProcess(Process.myPid())
                                    error("Own process did not terminate")
                                } catch (error: Throwable) { failAsynchronously(error) }
                            }
                        }
                    }
                })
                activity.setContent {
                    val snapshot = rendered.value
                    MaterialTheme {
                        Surface(Modifier.fillMaxSize()) {
                            Column(Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(12.dp)) {
                                ExpeditionHardwareScreen(snapshot, content, input, reduceMotion = false)
                            }
                        }
                    }
                    SideEffect {
                        val complete = snapshot.active?.wiring?.completed == true
                        if (complete) composedAt.compareAndSet(0, SystemClock.elapsedRealtimeNanos())
                        completedTree.set(complete)
                    }
                    LaunchedEffect(snapshot.active?.wiring?.completed) {
                        try {
                            if (snapshot.active?.wiring?.completed != true) {
                                val first = withFrameNanos { it }
                                val second = withFrameNanos { it }
                                check(second > first)
                                initialFrames.set(listOf(first, second)); stable.countDown()
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Throwable) { failAsynchronously(error) }
                    }
                }
            }
            check(stable.await(15, TimeUnit.SECONDS)) { "Initial incomplete wiring was not stable for two real frames" }
            failure.get()?.let { throw it }
            awaitHardwarePixelsAndSave(directory, id, "initial")
            clickK2(scenario, input, route)
            if (failed.await(15, TimeUnit.SECONDS)) throw AssertionError("Fault preparation failed without killing", failure.get())
            error("Own process did not terminate during the animation window")
        } catch (error: Throwable) {
            recordFailure(directory, id, error)
            throw error
        } finally { scenario?.close() }
    }

    @Test fun verifyCompletionAfterFreshProcess() {
        val id = runId()
        val directory = directory(id)
        check(directory.isDirectory) { "Run prepareCompletionThenKillOwnProcess first with the same UUID" }
        var scenario: ActivityScenario<ComponentActivity>? = null
        try {
            check(!File(directory, "failed.json").exists() && !external(id, "failed.json").exists()) { "Preparation reported a failure; an armed marker alone is insufficient" }
            val marker = expeditionJson.parseToJsonElement(File(directory, "armed.json").readText()).jsonObject
            val oldPid = marker.getValue("pid").jsonPrimitive.int
            val newPid = Process.myPid()
            assertNotEquals("Verification must run in a fresh process", oldPid, newPid)
            val committed = marker.getValue("commitElapsedNanos").jsonPrimitive.long
            val observed = marker.getValue("observedElapsedNanos").jsonPrimitive.long
            val requested = marker.getValue("killRequestElapsedNanos").jsonPrimitive.long
            assertTrue(observed - committed in 0L until 250_000_000L)
            assertTrue(requested - committed in 0L until 300_000_000L)
            val draws = marker.getValue("drawSystemNanos").jsonArray.map { it.jsonPrimitive.long }
            assertEquals(2, draws.size); assertTrue(draws[1] > draws[0])
            val drawTimes = marker.getValue("drawElapsedNanos").jsonArray.map { it.jsonPrimitive.long }
            val composed = marker.getValue("composedElapsedNanos").jsonPrimitive.long
            assertEquals(2, drawTimes.size)
            assertTrue(composed >= committed && drawTimes[0] >= composed && drawTimes[1] > drawTimes[0] && observed >= drawTimes[1])
            val expectedRaw = File(directory, "expected-state.json").readText()
            val expectedSha = expeditionSha(expectedRaw.toByteArray(Charsets.UTF_8))
            assertEquals(marker.getValue("expectedSha").jsonPrimitive.content, expectedSha)
            val expected = expeditionJson.decodeFromString<ExpeditionDeviceState>(expectedRaw)
            val action = expeditionJson.decodeFromString<ExpeditionAction>(File(directory, "completion-action.json").readText())
            assertEquals(marker.getValue("operationId").jsonPrimitive.content, action.actionId)
            assertTrue(expected.snapshot.active!!.wiring!!.completed)
            assertEquals(ExpeditionStatus.REPAIRED, expected.snapshot.active!!.status)
            assertFalse(expected.snapshot.active!!.keyPartAcquired)
            val store = AtomicExpeditionStore(File(directory, "device"))
            assertEquals(expected, store.read())
            val content = content()
            val device = ExpeditionDevice(content, store, AndroidExpeditionClock(), "expedition-simulator", expected.snapshot.controllerId)
            assertEquals(expected, device.durableState())
            val repeatedOperation = device.applyHardwareAction(action)
            assertEquals(expected.snapshot, repeatedOperation.snapshot)
            assertTrue(repeatedOperation.effects.isEmpty())
            assertEquals(expected, device.durableState())

            val rendered = mutableStateOf(device.state.snapshot)
            val stable = CountDownLatch(1)
            val results = LinkedBlockingQueue<ExpeditionReduction>()
            val errors = AtomicReference<Throwable?>(null)
            val route = AtomicReference("not_triggered")
            val input: (GameButton, ButtonPhase) -> Unit = { button, phase ->
                try {
                    val reduction = requireNotNull(device.input(button, phase, SystemClock.elapsedRealtime()))
                    rendered.value = device.state.snapshot
                    if (button == GameButton.K2 && phase == ButtonPhase.UP) results.offer(reduction)
                } catch (error: Throwable) { errors.set(error) }
            }
            scenario = ActivityScenario.launch(ComponentActivity::class.java)
            scenario.onActivity { activity -> activity.setContent {
                MaterialTheme {
                    Surface(Modifier.fillMaxSize()) {
                        Column(Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(12.dp)) {
                            ExpeditionHardwareScreen(rendered.value, content, input, reduceMotion = false)
                        }
                    }
                }
                LaunchedEffect(Unit) { withFrameNanos { it }; withFrameNanos { it }; stable.countDown() }
            } }
            check(stable.await(15, TimeUnit.SECONDS)) { "Restored completed screen did not render" }
            awaitHardwarePixelsAndSave(directory, id, "reopened")
            assertEquals(expected, device.durableState())
            clickK2(scenario, input, route)
            val attempt = results.poll(10, TimeUnit.SECONDS)
            errors.get()?.let { throw it }
            check(attempt != null) { "Restored K2 did not reach ExpeditionDevice.input" }
            assertFalse(attempt.result.accepted)
            assertEquals("ALREADY_REPAIRED", attempt.result.code)
            assertTrue(attempt.effects.isEmpty())
            val after = device.durableState()
            assertEquals(expected.snapshot.active, after.snapshot.active)
            assertEquals(expected.snapshot.milestones, after.snapshot.milestones)
            assertEquals(expected.snapshot.inventory, after.snapshot.inventory)
            assertEquals(expected.snapshot.ownedEquipment, after.snapshot.ownedEquipment)
            assertEquals(expected.snapshot.archives, after.snapshot.archives)
            assertEquals(expected.snapshot.chapterSouvenir, after.snapshot.chapterSouvenir)
            assertEquals(expected.snapshot.focus, after.snapshot.focus)
            assertEquals(expected.sessions, after.sessions)
            assertEquals(after, store.read())
            report(directory, id, "verified", buildJsonObject {
                put("status", "passed"); put("runId", id); put("oldPid", oldPid); put("newPid", newPid)
                put("durableStateEqual", true); put("repeatedInputNoRewards", true)
                put("expectedSha", expectedSha); put("operationId", action.actionId)
                put("repeatedInputCode", attempt.result.code); put("inputRoute", route.get())
                put("drawSystemNanos", marker.getValue("drawSystemNanos"))
                put("commitElapsedNanos", committed); put("killRequestElapsedNanos", requested)
                put("verifiedAtUtcMillis", System.currentTimeMillis()); put("focusSeedSeconds", 1200)
            })
        } catch (error: Throwable) {
            recordFailure(directory, id, error)
            throw error
        } finally { scenario?.close() }
    }

    /** A migrated V3 save one rotation before repair; all synthetic accounting stays inside this UUID fault profile. */
    private fun legacyCompletionFixture(content: ExpeditionContent, controllerId: String): ExpeditionDeviceState {
        val world = ExpeditionSnapshot("legacy-fault-${UUID.randomUUID()}", "fault-device", controllerId, "expedition-simulator")
        val wiring = content.initialWiring(1)
        val solution = content.template(wiring.template).solution.toMutableList()
        val last = wiring.rotatableCells.last()
        solution[last] = Math.floorMod(solution[last] - 1, 4)
        val run = ExpeditionRun("legacy-fault-run", 1, ExpeditionStatus.EXPLORING, allocatedSeconds = 1200,
            position = content.map(1).find('G'), cargo = Materials(alloy = 2), claimedSites = setOf("A"), keyPartAcquired = true,
            wiring = wiring.copy(orientations = solution, selectedIndex = wiring.rotatableCells.lastIndex))
        val ledger = FocusAccounting.allocate(FocusAccounting.credit(world.focus,
            FocusCheckpoint("process-death-fixture", 1200, taskTitle = "旧行程恢复故障场景预置专注")), run.runId, 1200)
        return ExpeditionDeviceState(world.copy(active = run, focus = ledger, scene = ExpeditionScene.WIRING))
    }
    private fun prepareOneRotationRemaining(device: ExpeditionDevice) {
        val ready = device.state.snapshot
        check(ready.active!!.kind == RunKind.LEGACY && ready.active!!.contentVersion == 1)
        val preview = device.reducer.reduce(ready, ExpeditionAction("fixture-preview-only", ready.lastActionSeq + 1,
            ready.worldId, ready.worldEpoch, ExpeditionActionKind.ROTATE_WIRE))
        check("MODULE_INSTALLED" in preview.effects && preview.snapshot.active!!.wiring!!.completed)
        check(ready.active!!.keyPartAcquired && ready.scene == ExpeditionScene.WIRING && ready.input.hold == null)
    }
}
