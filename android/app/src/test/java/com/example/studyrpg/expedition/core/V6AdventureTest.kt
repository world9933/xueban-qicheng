package com.example.studyrpg.expedition.core

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.util.ArrayDeque
import kotlin.math.sqrt

class V6AdventureTest {
    @Test fun seasonHasCompleteContentAndConfiguredCosts() {
        assertEquals(7,V6Content.routes.count { it.chapter!=null })
        assertEquals(6,V6Content.routes.count { it.id.startsWith("side") })
        assertEquals(24,V6Content.events.size)
        assertEquals(setOf("故障","救援","遗迹","生态","运输","船员互动"),V6Content.events.map{it.category}.toSet())
        assertTrue(V6Content.events.groupBy{it.category}.values.all{it.size==4})
        assertTrue(V6Content.events.all { it.options.count{option->option.requiredModule==null&&option.requiredCompanion==null}>=2 })
        assertEquals(6,V6Content.modules.size)
        assertEquals(V6VoyageCost(),V6Content.route("ch2")!!.firstCost)
        assertEquals(V6VoyageCost(60),V6Content.route("ch3")!!.firstCost)
        assertEquals(V6VoyageCost(30),V6Content.route("ch3")!!.revisitCost)
        assertEquals(V6VoyageCost(45,3),V6Content.route("ch5")!!.firstCost)
        assertEquals(V6VoyageCost(45,4),V6Content.route("ch6")!!.firstCost)
        listOf("recovery","rescue","survey").forEach { family->
            assertEquals(V6VoyageCost(30),V6Content.route(family)!!.revisitCost)
            assertEquals(V6VoyageCost(45,1),V6Content.route("${family}_deep")!!.revisitCost)
        }
    }

    @Test fun everyChapterSideAndExpeditionCanBeCompletedWithoutOptionalEquipment() {
        V6Content.routes.forEach { route->
            val end=completeRoute(V6AdventureEngine.start("test-${route.id}",route.id,0))
            val result=V6AdventureEngine.completion(end)
            assertNotNull("${route.id} must return safely",result)
            assertEquals(route.rewards,result!!.fixedRewards)
            assertTrue(result.persistentFlags.contains("route:complete"))
        }
    }

    @Test fun allThreeRepeatLayoutsHaveDifferentGeometryAndAreCompletable() {
        listOf("recovery","rescue","survey","recovery_deep","rescue_deep","survey_deep").forEach { id->
            val states=(0L..2L).map { V6AdventureEngine.start("layout-$id-$it",id,it) }
            assertEquals(3,states.map{V6AdventureEngine.objectives(it).map{p->p.x to p.y}}.toSet().size)
            assertTrue(states.map{V6AdventureEngine.hazards(it)}.toSet().size>=2)
            states.forEach { assertNotNull(V6AdventureEngine.completion(completeRoute(it))) }
        }
    }

    @Test fun deterministicInputAndSaveRestoreHaveIdenticalResults() {
        val start=V6AdventureEngine.start("stable","ch2",777,modules=setOf("tractor","scanner"))
        val input=listOf(V6AdventureInput.ChooseRoute(1),V6AdventureInput.Move(1,0),V6AdventureInput.Scan,
            V6AdventureInput.Move(0,-1),V6AdventureInput.Pause,V6AdventureInput.Move(1,0),V6AdventureInput.Resume)
        val first=input.fold(start,V6AdventureEngine::apply)
        val json=Json { encodeDefaults=true }
        val restored=json.decodeFromString<V6VoyageState>(json.encodeToString(start))
        assertEquals(first,input.fold(restored,V6AdventureEngine::apply))
        assertEquals(first,json.decodeFromString<V6VoyageState>(json.encodeToString(first)))
    }

    @Test fun alternateRoutesRemainCompletableWithBasicToolsIncludingDrift() {
        listOf("ch1","ch6","recovery","rescue_deep","survey_deep").forEach { routeId->
            (1..2).forEach { choice->
                val initial=V6AdventureEngine.start("choice-$routeId-$choice",routeId,choice.toLong())
                assertNotNull(V6AdventureEngine.completion(completeRoute(initial,choice)))
            }
        }
    }

    @Test fun revisitKeepsRepairedSitesAndNeverReissuesFixedRewards() {
        val first=V6AdventureEngine.completion(completeRoute(V6AdventureEngine.start("first","ch2",3)))!!
        val revisit=V6AdventureEngine.start("again","ch2",4,completedBefore=true,persistentFlags=first.persistentFlags)
        assertFalse(V6AdventureEngine.repairedScenery(revisit).isEmpty())
        assertTrue(V6AdventureEngine.objectives(revisit).none{it.id=="crew"})
        val result=V6AdventureEngine.completion(completeRoute(revisit))!!
        assertTrue(result.fixedRewards.isEmpty())
        assertTrue(result.persistentFlags.containsAll(first.persistentFlags))
        assertTrue(result.materials>0)
    }

    @Test fun movementCannotAutoOpenEventsOrRepeatEmptySiteDialogs() {
        var state=V6AdventureEngine.start("movement","ch1",0).copy(phase=V6VoyagePhase.DRIVING,segment=1,x=130,y=95)
        repeat(3){state=V6AdventureEngine.apply(state,V6AdventureInput.Move(1,0))}
        assertEquals(V6VoyagePhase.DRIVING,state.phase)
        assertNull(state.activeEventId)
        val old=state.copy(completed=setOf("archive"),scanned=setOf("archive"),message="previous")
        val moved=V6AdventureEngine.apply(old,V6AdventureInput.Move(0,1))
        assertEquals("previous",moved.message)
        assertEquals(V6VoyagePhase.DRIVING,moved.phase)
    }

    @Test fun scannerAndEcologyCompanionExpandRealDetectionRadius() {
        val basic=V6AdventureEngine.start("scan","ch1",0)
        assertEquals(35,V6AdventureEngine.scanRange(basic))
        assertEquals(65,V6AdventureEngine.scanRange(basic.copy(modules=setOf("scanner"))))
        assertEquals(75,V6AdventureEngine.scanRange(basic.copy(modules=setOf("scanner"),companions=setOf("qiqi"))))
        val positioned=basic.copy(phase=V6VoyagePhase.DRIVING,x=10,y=95)
        assertFalse("signal" in V6AdventureEngine.apply(positioned,V6AdventureInput.Scan).scanned)
        assertTrue("signal" in V6AdventureEngine.apply(positioned.copy(modules=setOf("scanner")),V6AdventureInput.Scan).scanned)
    }

    @Test fun tractorAndStabilizerChangeMovementAndShieldAbsorbsOnce() {
        val base=V6AdventureEngine.start("move","ch2",0).copy(phase=V6VoyagePhase.DRIVING,towingId="cargo")
        assertEquals(4,V6AdventureEngine.apply(base,V6AdventureInput.Move(1,0)).x-base.x)
        assertEquals(7,V6AdventureEngine.apply(base.copy(modules=setOf("tractor")),V6AdventureInput.Move(1,0)).x-base.x)
        val drift=base.copy(towingId=null,routeChoice=1,steps=5)
        assertEquals(3,V6AdventureEngine.apply(drift,V6AdventureInput.Move(0,-1)).x-drift.x)
        assertEquals(0,V6AdventureEngine.apply(drift.copy(modules=setOf("stabilizer")),V6AdventureInput.Move(0,-1)).x-drift.x)
        val h=V6AdventureEngine.hazards(base).first()
        val impact=base.copy(x=h.x-h.radius-10,y=h.y,towingId=null,modules=setOf("shield"))
        val protected=V6AdventureEngine.apply(impact,V6AdventureInput.Move(1,0))
        assertTrue(protected.shieldUsed)
        assertEquals(0,protected.impacts)
        assertEquals(1,V6AdventureEngine.apply(protected,V6AdventureInput.Move(1,0)).impacts)
    }

    @Test fun mechanicAndSampleBayImproveRealOperations() {
        val basic=V6AdventureEngine.start("work","prologue",0).copy(phase=V6VoyagePhase.DRIVING,x=45,y=105,scanned=setOf("ignition"))
        assertFalse("ignition" in V6AdventureEngine.apply(basic,V6AdventureInput.Interact).completed)
        val assisted=V6AdventureEngine.apply(basic.copy(companions=setOf("maoding")),V6AdventureInput.Interact)
        val firstStep=V6AdventureEngine.operationSequence(assisted,V6AdventureEngine.objectives(assisted).first{it.id=="ignition"})[0]
        val assistedStep=V6AdventureEngine.apply(assisted,V6AdventureInput.ChooseEvent(firstStep))
        assertEquals(2,assistedStep.work["ignition"])
        assertTrue("ignition" in V6AdventureEngine.apply(assistedStep,V6AdventureInput.ChooseEvent(2)).completed)
        val ecology=V6AdventureEngine.start("sample","ch4",0).copy(phase=V6VoyagePhase.DRIVING,segment=2,x=215,y=90,scanned=setOf("sample"))
        assertEquals(1,V6AdventureEngine.apply(ecology,V6AdventureInput.Interact).samples)
        val equipped=V6AdventureEngine.apply(ecology.copy(modules=setOf("sample_bay")),V6AdventureInput.Interact)
        assertEquals(2,equipped.samples)
        assertEquals(2,V6AdventureEngine.apply(equipped,V6AdventureInput.Interact).samples)
    }

    @Test fun eventOptionsRespectEquipmentAndCannotBeClaimedTwice() {
        val base=V6AdventureEngine.start("event","ch1",0).copy(phase=V6VoyagePhase.EVENT,segment=1,
            activeEventId="relic_1",activeObjectiveId="archive",scanned=setOf("archive"))
        val unavailable=V6AdventureEngine.apply(base,V6AdventureInput.ChooseEvent(2))
        assertEquals(V6VoyagePhase.EVENT,unavailable.phase)
        assertEquals(0,unavailable.materials)
        val ready=base.copy(modules=setOf("decoder"))
        val done=V6AdventureEngine.apply(ready,V6AdventureInput.ChooseEvent(2))
        assertEquals(V6VoyagePhase.DRIVING,done.phase)
        assertEquals(2,done.logs.size)
        assertEquals(done,V6AdventureEngine.apply(done,V6AdventureInput.ChooseEvent(2)))
        assertTrue("log:archive" in done.flags)
    }

    @Test fun transitKeepsVoyageIdentityAndDefersSettlementUntilFinalScene() {
        var state=V6AdventureEngine.start("one-charge","ch1",5).copy(phase=V6VoyagePhase.DRIVING)
        val objectiveIds=V6AdventureEngine.objectives(state).map{it.id}.toSet()
        state=state.copy(completed=objectiveIds,scanned=objectiveIds)
        val transit=V6AdventureEngine.apply(state,V6AdventureInput.Dock)
        assertEquals("one-charge",transit.id)
        assertEquals(1,transit.segment)
        assertEquals(V6VoyagePhase.ROUTE_SELECT,transit.phase)
        assertNull(V6AdventureEngine.completion(transit))
        assertTrue(transit.completed.containsAll(objectiveIds))
        assertNotEquals(V6AdventureEngine.objectives(state),V6AdventureEngine.objectives(transit))
        assertNotEquals(V6AdventureEngine.hazards(state),V6AdventureEngine.hazards(transit))
    }

    @Test fun wrongFacilitySequenceIsSafeAndSavedOperationCanContinue() {
        val initial=V6AdventureEngine.start("operation","prologue",2).copy(phase=V6VoyagePhase.DRIVING,x=45,y=105,scanned=setOf("ignition"))
        val panel=V6AdventureEngine.apply(initial,V6AdventureInput.Interact)
        val objective=V6AdventureEngine.objectives(panel).first{it.id=="ignition"}
        val sequence=V6AdventureEngine.operationSequence(panel,objective)
        val wrong=V6AdventureEngine.apply(panel,V6AdventureInput.ChooseEvent((sequence[0]+1)%3))
        assertEquals(1,wrong.operationErrors)
        assertEquals(panel.completed,wrong.completed)
        val saved=Json.decodeFromString<V6VoyageState>(Json.encodeToString(wrong))
        val done=sequence.fold(saved){s,index->V6AdventureEngine.apply(s,V6AdventureInput.ChooseEvent(index))}
        assertTrue("ignition" in done.completed)
        assertEquals(V6VoyagePhase.DRIVING,done.phase)
    }

    @Test fun pauseAndTerminalStatesBlockGameplayAndDockRequiresActualObjectives() {
        val base=V6AdventureEngine.start("guard","ch6",0)
        val playing=V6AdventureEngine.apply(base,V6AdventureInput.ChooseRoute(0))
        val paused=V6AdventureEngine.apply(playing,V6AdventureInput.Pause)
        assertEquals(paused,V6AdventureEngine.apply(paused,V6AdventureInput.Move(1,0)))
        assertEquals(playing,V6AdventureEngine.apply(paused,V6AdventureInput.Resume))
        assertNull(V6AdventureEngine.completion(V6AdventureEngine.apply(playing,V6AdventureInput.Dock)))
        val abandoned=V6AdventureEngine.apply(paused,V6AdventureInput.Abandon)
        assertEquals(V6VoyagePhase.ABANDONED,abandoned.phase)
        assertEquals(abandoned,V6AdventureEngine.apply(abandoned,V6AdventureInput.Resume))
        assertNull(V6AdventureEngine.completion(abandoned))
        assertEquals(playing,V6AdventureEngine.apply(playing,V6AdventureInput.Move(100,100)))
    }

    private fun completeRoute(initial:V6VoyageState,choice:Int=0):V6VoyageState {
        var state=initial
        var guard=0
        while(state.phase!=V6VoyagePhase.COMPLETE&&guard++<4) {
        state=V6AdventureEngine.apply(state,V6AdventureInput.ChooseRoute(choice))
        V6AdventureEngine.objectives(state).filterNot{it.optional}.forEach { objective->
            if(objective.id !in state.completed) {
                state=travel(state,objective.x,objective.y)
                state=V6AdventureEngine.apply(state,V6AdventureInput.Scan)
                when(objective.kind) {
                    V6ObjectiveKind.SCAN->Unit
                    V6ObjectiveKind.EVENT->{state=V6AdventureEngine.apply(state,V6AdventureInput.Interact);state=V6AdventureEngine.apply(state,V6AdventureInput.ChooseEvent(0))}
                    V6ObjectiveKind.TOW,V6ObjectiveKind.ESCORT->{state=V6AdventureEngine.apply(state,V6AdventureInput.Tow);state=travel(state,20,120);state=V6AdventureEngine.apply(state,V6AdventureInput.Dock)}
                    V6ObjectiveKind.POWER,V6ObjectiveKind.REPAIR->{
                        state=V6AdventureEngine.apply(state,V6AdventureInput.Interact)
                        while(state.activeOperationId!=null) {
                            val progress=state.work[objective.id]?:0
                            val step=V6AdventureEngine.operationSequence(state,objective)[progress]
                            state=V6AdventureEngine.apply(state,V6AdventureInput.ChooseEvent(step))
                        }
                    }
                    else->state=V6AdventureEngine.apply(state,V6AdventureInput.Interact)
                }
                assertTrue("${state.routeId} ${objective.id}: ${state.message}",objective.id in state.completed)
            }
        }
        if(state.phase==V6VoyagePhase.DRIVING){state=travel(state,20,120);state=V6AdventureEngine.apply(state,V6AdventureInput.Dock)}
        }
        return state
    }
    private fun travel(state:V6VoyageState,tx:Int,ty:Int):V6VoyageState {
        if(distance(state.x,state.y,tx,ty)<=17)return state
        val speed=if(state.towingId!=null&&"tractor" !in state.modules)4 else 7
        val directions=listOf(1 to 0,-1 to 0,0 to 1,0 to -1)
        val drifting=state.routeChoice==1&&"stabilizer" !in state.modules
        val start=Triple(state.x,state.y,if(drifting)state.steps%6 else 0)
        val queue=ArrayDeque<Triple<Int,Int,Int>>()
        val prior=mutableMapOf<Triple<Int,Int,Int>,Pair<Triple<Int,Int,Int>,Pair<Int,Int>>>()
        val seen=mutableSetOf(start);queue.add(start)
        var target:Triple<Int,Int,Int>?=null
        while(queue.isNotEmpty()) {
            val p=queue.removeFirst()
            if(distance(p.first,p.second,tx,ty)<=17){target=p;break}
            directions.forEach { direction->
                val drift=if(drifting&&p.third==5)3 else 0
                val next=Triple((p.first+direction.first*speed+drift).coerceIn(8,232),
                    (p.second+direction.second*speed).coerceIn(8,132),if(drifting)(p.third+1)%6 else 0)
                if(next !in seen&&V6AdventureEngine.canOccupy(state,next.first,next.second)) {
                    seen.add(next);prior[next]=p to direction;queue.add(next)
                }
            }
        }
        checkNotNull(target) { "Unreachable ${state.routeId}/layout${state.layout}: $tx,$ty" }
        val path=mutableListOf<Pair<Int,Int>>()
        var cursor=target!!
        while(cursor!=start){val link=prior.getValue(cursor);path.add(link.second);cursor=link.first}
        return path.asReversed().fold(state){s,d->V6AdventureEngine.apply(s,V6AdventureInput.Move(d.first,d.second))}
    }
    private fun distance(a:Int,b:Int,c:Int,d:Int)=sqrt(((a-c)*(a-c)+(b-d)*(b-d)).toDouble())
}
