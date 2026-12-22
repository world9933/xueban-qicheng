package com.example.studyrpg.v6

import android.content.Intent
import android.graphics.Rect
import android.os.*
import android.view.*
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import androidx.compose.ui.window.DialogWindowProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.example.studyrpg.MainActivity
import com.example.studyrpg.expedition.core.*
import com.example.studyrpg.expedition.runtime.*
import com.example.studyrpg.expedition.ui.ExactDemoNamespaceGuard
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** No Compose rule, recomposer override, test clock, or direct game input during the measured window. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion=29)
class V6NaturalFrameTest {
    private val instrumentation get()=InstrumentationRegistry.getInstrumentation()
    private val context get()=instrumentation.targetContext
    private val automation get()=instrumentation.uiAutomation
    private val profile="expedition-simulator"
    private val store get()=AtomicExpeditionStore(File(context.filesDir,"device-$profile"))
    private val evidence get()=File(context.getExternalFilesDir(null),"qa/v6-natural-frames").also{it.mkdirs()}
    private data class Sample(val observed:Long,val intended:Long,val vsync:Long,val duration:Long,val first:Long)

    @Test fun naturalChoreographerDrivesThirtySecondsOfActualInput() {
        val guard=ExactDemoNamespaceGuard(context,profile)
        var scenario:ActivityScenario<MainActivity>?=null
        var measuredWindow:Window?=null
        val thread=HandlerThread("v6-natural-frame-metrics").also{it.start()}
        val samples=Collections.synchronizedList(mutableListOf<Sample>())
        val collecting=AtomicBoolean(false)
        val dropped=AtomicInteger(0)
        val listener=Window.OnFrameMetricsAvailableListener{_,metrics,drop->
            if(collecting.get()){
                val copy=FrameMetrics(metrics)
                samples.add(Sample(System.nanoTime(),copy.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP),
                    copy.getMetric(FrameMetrics.VSYNC_TIMESTAMP),copy.getMetric(FrameMetrics.TOTAL_DURATION),
                    copy.getMetric(FrameMetrics.FIRST_DRAW_FRAME)))
                dropped.addAndGet(drop)
            }
        }
        try {
            guard.prepare()
            // Explicit isolated performance fixture. It grants no study, currency, completion, or real hardware evidence.
            val content=context.assets.open(ExpeditionContent.ASSET_PATH).bufferedReader().use{ExpeditionContent.parse(it.readText())}
            val fresh=ExpeditionDevice(content,store,AndroidExpeditionClock(),profile,"synthetic-performance-fixture").durableState()
            val world=fresh.snapshot.v6!!
            val voyage=V6AdventureEngine.apply(V6AdventureEngine.start("synthetic-performance-${UUID.randomUUID()}","prologue",73L,world.installedModules),V6AdventureInput.ChooseRoute(0))
            store.write(fresh.copy(page=DevicePage.EXPLORE,lowMotion=false,snapshot=fresh.snapshot.copy(
                revision=fresh.snapshot.revision+1,v6=world.copy(voyage=voyage,licenses=world.licenses+"prologue"),
                message="独立性能测试现场，不代表真实成长")))
            File(evidence,"fixture-before.json").writeText(expeditionJson.encodeToString(store.read()!!))
            scenario=ActivityScenario.launch(Intent(context,MainActivity::class.java).putExtra("expeditionProfile",profile)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            clickLabel("设备")
            clickLabel("打开设备屏幕")
            clickLabel("切换到800乘480硬件预览")
            waitFor{findLabel("航行目标")!=null}
            val windows=mutableListOf<Window>()
            instrumentation.runOnMainSync {
                fun visit(view:View){
                    if(view is DialogWindowProvider)windows.add(view.window)
                    if(view is ViewGroup)for(i in 0 until view.childCount)visit(view.getChildAt(i))
                }
                WindowInspector.getGlobalWindowViews().forEach(::visit)
                measuredWindow=windows.distinct().singleOrNull{it.decorView.hasWindowFocus()}
                    ?: error("Expected the focused hardware Dialog window; measuring MainActivity would miss its frames")
                measuredWindow!!.addOnFrameMetricsAvailableListener(listener,Handler(thread.looper))
            }
            SystemClock.sleep(2_000) // Natural Choreographer warmup; no test scheduler exists in this class.
            val before=store.read()!!
            assertFalse(before.lowMotion)
            assertEquals(V6VoyagePhase.DRIVING,before.snapshot.v6!!.voyage!!.phase)
            shell("dumpsys gfxinfo ${context.packageName} reset")
            val start=System.nanoTime()
            val wallStart=SystemClock.elapsedRealtime()
            collecting.set(true)
            var keys=0
            while(SystemClock.elapsedRealtime()-wallStart<30_000){
                val key=listOf(KeyEvent.KEYCODE_DPAD_RIGHT,KeyEvent.KEYCODE_DPAD_UP,KeyEvent.KEYCODE_DPAD_LEFT,KeyEvent.KEYCODE_DPAD_DOWN)[(keys/8)%4]
                val at=SystemClock.uptimeMillis()
                assertTrue(automation.injectInputEvent(KeyEvent(at,at,KeyEvent.ACTION_DOWN,key,0),true))
                assertTrue(automation.injectInputEvent(KeyEvent(at,SystemClock.uptimeMillis(),KeyEvent.ACTION_UP,key,0),true))
                keys++
                SystemClock.sleep(120)
            }
            val end=System.nanoTime()
            collecting.set(false)
            val after=store.read()!!
            val elapsed=(end-start)/1_000_000_000.0
            val collected=synchronized(samples){samples.toList()}.filter{it.observed in start..end && it.duration>0 && it.first==0L}
            val durations=collected.map{it.duration/1_000_000.0}.sorted()
            val frameTimes=collected.map{it.vsync}.filter{it>0}.distinct().sorted()
            val intervals=frameTimes.zipWithNext{a,b->(b-a)/1_000_000.0}.sorted()
            fun percentile(values:List<Double>,fraction:Double)=values.getOrElse(((values.size-1)*fraction).toInt()){0.0}
            val fps=collected.size/elapsed
            var bounds=Rect()
            instrumentation.runOnMainSync{measuredWindow!!.decorView.getGlobalVisibleRect(bounds)}
            File(evidence,"frames.csv").writeText("observedNanos,intendedVsync,actualVsync,totalDurationNanos,firstDraw\n"+
                collected.joinToString("\n"){"${it.observed},${it.intended},${it.vsync},${it.duration},${it.first}"})
            File(evidence,"gfxinfo.txt").writeText(shell("dumpsys gfxinfo ${context.packageName} framestats"))
            File(evidence,"fixture-after.json").writeText(expeditionJson.encodeToString(after))
            File(evidence,"result.json").writeText(buildJsonObject {
                put("fixture","synthetic performance scene only; no real growth claim")
                put("clock","natural Android Choreographer; no ComposeTestRule")
                put("model",Build.MODEL);put("api",Build.VERSION.SDK_INT);put("package",context.packageName)
                put("display",shell("wm size")+shell("wm density"));put("window",bounds.toShortString())
                put("measuredWindow","focused Compose Dialog via DialogWindowProvider")
                put("startNanos",start);put("endNanos",end);put("elapsedSeconds",elapsed)
                put("frames",collected.size);put("fps",fps);put("p95FrameDurationMillis",percentile(durations,.95))
                put("p95FrameIntervalMillis",percentile(intervals,.95));put("p99FrameIntervalMillis",percentile(intervals,.99))
                put("over33msFrames",durations.count{it>33.333});put("callbackReportsDropped",dropped.get())
                put("inputKeyPairs",keys);put("startSteps",before.snapshot.v6!!.voyage!!.steps);put("endSteps",after.snapshot.v6!!.voyage!!.steps)
                put("averageAtLeast30Fps",fps>=30);put("p95Within33ms",percentile(intervals,.95)<=33.334)
            }.toString())
            assertTrue("Natural draw sample must contain rendered frames",collected.size>30)
            assertTrue("Actual Android vsync timestamps must be available",frameTimes.size>30)
            assertEquals("No callback reports may be lost",0,dropped.get())
            assertTrue("Actual keys must move the durable voyage",after.snapshot.v6!!.voyage!!.steps>before.snapshot.v6!!.voyage!!.steps+4)
            assertEquals(before.snapshot.v5!!.energy,after.snapshot.v5!!.energy)
            assertEquals(0L,after.snapshot.v6!!.universe.totalRealSeconds)
            // Performance values are preserved even below target; the report must state the observed limitation.
        } finally {
            collecting.set(false)
            instrumentation.runOnMainSync{measuredWindow?.removeOnFrameMetricsAvailableListener(listener)}
            thread.quitSafely();thread.join(2_000)
            scenario?.close();instrumentation.waitForIdleSync();guard.restore()
        }
    }

    private fun shell(command:String)=ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).bufferedReader().use{it.readText()}
    private fun waitFor(condition:()->Boolean){val deadline=SystemClock.elapsedRealtime()+20_000;while(SystemClock.elapsedRealtime()<deadline){if(condition())return;SystemClock.sleep(150)};error("Natural UI wait timed out")}
    private fun findLabel(label:String):AccessibilityNodeInfo? {
        fun visit(node:AccessibilityNodeInfo):AccessibilityNodeInfo? {
            if(node.isVisibleToUser&&(node.text?.toString()?.trim()==label||node.contentDescription?.toString()?.trim()==label))return node
            for(i in 0 until node.childCount){val child=node.getChild(i)?:continue;visit(child)?.let{return it}}
            return null
        }
        return automation.rootInActiveWindow?.let(::visit)
    }
    private fun clickLabel(label:String) {
        val started=SystemClock.elapsedRealtime()
        waitFor{
            if(findLabel(label)!=null)true else {
                if(SystemClock.elapsedRealtime()-started>1_000){
                    fun scroll(node:AccessibilityNodeInfo):Boolean {
                        if(node.isVisibleToUser&&node.isScrollable&&node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD))return true
                        for(i in 0 until node.childCount){val child=node.getChild(i)?:continue;if(scroll(child))return true}
                        return false
                    }
                    automation.rootInActiveWindow?.let(::scroll)
                }
                false
            }
        }
        var node=requireNotNull(findLabel(label))
        while(!node.isClickable&&node.parent!=null)node=node.parent
        check(node.performAction(AccessibilityNodeInfo.ACTION_CLICK)){"Cannot activate $label"}
        SystemClock.sleep(350)
    }
}
