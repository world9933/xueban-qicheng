package com.example.studyrpg.expedition.core

import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

class V6EconomyTest {
    private val content=ExpeditionContent.parse(javaClass.classLoader!!.getResource(ExpeditionContent.ASSET_PATH)!!.readText())
    private inner class Game(val world:String="economic-world") {
        val reducer=ExpeditionReducer(content)
        var s=V6Engine.migrate(reducer.newWorldV5(world,"device","controller","expedition-simulator"),1_789_300_000_000)
        var now=1_789_300_000_000L
        fun credit(id:String,seconds:Long,locked:Long=0,goal:String?=null):ExpeditionReduction {
            now+=seconds*1000
            val a=ExpeditionAction("credit:$id:$seconds:${s.lastActionSeq+1}",s.lastActionSeq+1,s.worldId,s.worldEpoch,ExpeditionActionKind.CREDIT_FOCUS,
                checkpoint=FocusCheckpoint(id,seconds,cumulativeVerifiedLockSeconds=locked,rewardRulesVersion=6,voyageGoalId=goal,utcMillis=now))
            return reducer.reduce(s,a).also{s=it.snapshot;assertTrue(it.result.toString(),it.result.accepted)}
        }
        fun command(name:String,target:String?=null,id:String="a:${s.lastActionSeq+1}"):ExpeditionReduction {
            val a=action(name,target,id);return reducer.reduce(s,a).also{s=it.snapshot}
        }
        fun action(name:String,target:String?=null,id:String="a:${s.lastActionSeq+1}")=ExpeditionAction(id,s.lastActionSeq+1,s.worldId,s.worldEpoch,
            ExpeditionActionKind.V6_COMMAND,optionId=name,targetId=target,utcMillis=now)
        fun reload(){s=ExpeditionContent.json.decodeFromString(ExpeditionContent.json.encodeToString(s))}
    }
    @Test fun ordinaryAndLockedNinetyMinutesMatchConfiguredRates() {
        val ordinary=Game();ordinary.credit("ordinary",5400)
        val boxed=Game();boxed.credit("locked",5400,5400)
        assertEquals(90*120L,ordinary.s.v5!!.energy.balanceUnits)
        assertEquals(135*120L,boxed.s.v5!!.energy.balanceUnits)
        assertEquals(3L,boxed.s.v5!!.lockResources.balance)
        assertEquals(900L,boxed.s.v5!!.lockResources.remainderSeconds)
        assertEquals(ordinary.s.v6!!.universe.surveyUnits,boxed.s.v6!!.universe.surveyUnits)
    }
    @Test fun exchangeHasSeparateSourceAndNoStudyOrChartInflationAndRetryIsIdempotent() {
        val g=Game();g.credit("lock",1500,1500)
        val before=g.s;val a=g.action("exchange",id="exchange-one")
        val result=g.reducer.reduce(g.s,a);assertTrue(result.result.accepted);g.s=result.snapshot;g.reload()
        assertEquals(before.v5!!.energy.balanceUnits+1800,g.s.v5!!.energy.balanceUnits)
        assertEquals(0L,g.s.v5!!.lockResources.balance)
        assertEquals(before.v5.study,g.s.v5!!.study);assertEquals(before.v6!!.universe,g.s.v6!!.universe)
        assertEquals(g.s,g.reducer.reduce(g.s,a).snapshot)
        assertTrue(g.s.v5!!.energy.lots.last().source.sessionId.startsWith("exchange:"))
    }
    @Test fun firstFreeDepartureThenRevisitCostsFiveAndActiveResumeNeverPays() {
        val g=Game();g.credit("ordinary",600)
        val before=g.s.v5!!.energy.balanceUnits
        assertTrue(g.command("depart","prologue").result.accepted)
        val run=g.s.v6!!.voyage!!;g.reload()
        assertFalse(g.command("depart","prologue").result.accepted)
        assertEquals(run,g.s.v6!!.voyage)
        assertEquals(before,g.s.v5!!.energy.balanceUnits)
        assertTrue(g.command("adventure","abandon").result.accepted)
        assertTrue(g.command("depart","prologue").result.accepted)
        assertEquals(before-600,g.s.v5!!.energy.balanceUnits)
        assertEquals(2,g.s.v6!!.transactions.count{it.kind=="DEPARTURE"})
    }
    @Test fun lockedOrInvalidRouteDoesNotDeductOrCreateScene() {
        val g=Game();g.credit("ordinary",3600)
        val before=g.s.v5
        assertFalse(g.command("depart","ch6").result.accepted)
        assertFalse(g.command("depart","unknown").result.accepted)
        assertNull(g.s.v6!!.voyage);assertEquals(before,g.s.v5)
    }
    @Test fun upgradeRequiresThresholdBeforeDeductionAndCannotChargeTwice() {
        val g=Game();g.credit("ordinary",3600)
        val money=g.s.v5!!.energy.balanceUnits
        assertFalse(g.command("surveyUpgrade").result.accepted)
        assertEquals(money,g.s.v5!!.energy.balanceUnits);assertNull(g.s.v6!!.universe.construction)
        g.credit("more",10800)
        assertTrue(g.command("surveyUpgrade").result.accepted)
        val paid=g.s.v5!!.energy.balanceUnits
        assertFalse(g.command("surveyUpgrade").result.accepted)
        assertEquals(paid,g.s.v5!!.energy.balanceUnits)
        val history=g.s.v6!!.universe.contributions
        g.now+=61_000;g.s=V6Engine.advance(g.s,g.now);g.credit("new",1200)
        assertEquals(9L,g.s.v6!!.universe.completedPlanets)
        assertEquals(history,g.s.v6!!.universe.contributions.take(history.size))
    }
    @Test fun encountersUseCumulativeSlotsAcrossSplitsAndReloads() {
        val whole=Game("fixed-seed");whole.credit("all",150_000)
        val split=Game("fixed-seed")
        repeat(100){i->split.credit("segment$i",1500);split.reload()}
        assertEquals(whole.s.v6!!.encounters.map{it.slot to it.kind},split.s.v6!!.encounters.map{it.slot to it.kind})
        assertTrue(whole.s.v6!!.encounters.any{it.kind=="NONE"})
        assertTrue(whole.s.v6!!.encounters.any{it.kind!="NONE"})
        val before=split.s.v6!!.encounters
        split.credit("segment99",1500)
        assertEquals(before,split.s.v6!!.encounters)
    }
    @Test fun crystalClueDoesNotNeedPaidRouteAndPaysAtMostOneAfterThreeSteps() {
        val g=Game("clues");g.credit("ordinary",750_000)
        val e=g.s.v6!!.encounters.first{it.kind=="CRYSTAL"}
        val before=g.s.v5!!.lockResources.balance
        repeat(2){assertTrue(g.command("encounter",e.slot.toString()).result.accepted)}
        assertEquals(before,g.s.v5!!.lockResources.balance)
        g.reload();repeat(4){assertTrue(g.command("encounter",e.slot.toString()).result.accepted)}
        assertEquals(before+1,g.s.v5!!.lockResources.balance)
        assertEquals(0L,g.s.v5!!.lockResources.minted)
        assertEquals(1L,g.s.v5!!.lockResources.encounterMinted)
    }
    @Test fun goalsUseOnlyChosenActualInputAndDeepGoalOnlyVerifiedTime() {
        val g=Game();g.credit("normal",1500,goal="beacon_calibration")
        assertTrue(V6Rules.goalReady(g.s.v6!!,"beacon_calibration"))
        assertFalse(V6Rules.goalReady(g.s.v6!!,"sample_restoration"))
        g.credit("deep",9000,goal="deep_echo")
        assertEquals(0L,g.s.v6!!.goals["deep_echo"])
        g.credit("deep-locked",9000,9000,"deep_echo")
        assertTrue(V6Rules.goalReady(g.s.v6!!,"deep_echo"))
    }
    @Test fun migrationPreservesPaidRightsBalancesAndHistoryWithoutNewRewards() {
        val g=Game();val old=g.reducer.newWorldV5("old","device","controller","expedition-simulator")
        val paid=V5FocusAccounting.credit(old,FocusCheckpoint("historic",5400,cumulativeVerifiedLockSeconds=1500))
            .copy(regionAccess=setOf(1,3,5),ownedEquipment=setOf(Equipment.RACK))
        val migrated=V6Engine.migrate(paid,g.now)
        assertEquals(paid.v5!!.energy,migrated.v5!!.energy);assertEquals(paid.v5.lockResources,migrated.v5.lockResources)
        assertEquals(paid.v5.chart,migrated.v6!!.legacyChart)
        assertTrue(setOf("ch1","ch3","ch5").all{it in migrated.v6.licenses})
        assertTrue("tractor" in migrated.v6.ownedModules)
        assertTrue(migrated.v6.encounters.isEmpty());assertTrue(migrated.v6.transactions.isEmpty());assertTrue(migrated.v6.completedRoutes.isEmpty())
        assertEquals(5400L,migrated.v6.universe.totalRealSeconds)
        assertEquals(migrated,V6Engine.migrate(migrated,g.now+1000))
    }
    @Test fun economySimulationUsesActualFocusAndDepartureReducers() {
        for(days in listOf(7,30,90))for(mode in listOf("ordinary","locked","mixed")) {
            val g=Game("simulation:$days:$mode")
            g.s=g.s.copy(v6=g.s.v6!!.copy(completedRoutes=setOf("prologue","ch1","ch2")))
            var runs=0;var earned=0L;var consumed=0L
            repeat(days){day->
                val locked=when(mode){"locked"->5400L;"mixed"->2700L;else->0L}
                g.credit("day$day",5400,locked);earned+=(5400*2+locked)
                val route=if(mode=="locked")"recovery_deep"else"recovery"
                repeat(3){if(V6Engine.routeAvailability(g.s,route).enabled){val before=g.s.v5!!.energy.balanceUnits
                    assertTrue(g.command("depart",route).result.accepted);consumed+=before-g.s.v5!!.energy.balanceUnits
                    assertTrue(g.command("adventure","abandon").result.accepted);runs++}}
            }
            V5FocusAccounting.validate(g.s)
            println("V6_ECONOMY days=$days mode=$mode energyEarned=${earned/120.0} energySpent=${consumed/120.0} energySaved=${g.s.v5!!.energy.balanceUnits/120.0} crystalsMinted=${g.s.v5!!.lockResources.minted} crystalsSaved=${g.s.v5!!.lockResources.balance} departures=$runs")
            assertEquals(earned-consumed,g.s.v5!!.energy.balanceUnits)
        }
    }

    @Test fun completedLegacyConstructionCannotBeDowngradedByV6Advance() {
        val g=Game()
        g.s=g.s.copy(v5=g.s.v5!!.copy(buildings=g.s.v5!!.buildings+("greenhouse" to 2)),
            v6=g.s.v6!!.copy(buildings=g.s.v6!!.buildings+("greenhouse" to 1)))
        g.s=V6Engine.advance(g.s,g.now)
        assertEquals(2,g.s.v5!!.buildings["greenhouse"])
        assertEquals(2,g.s.v6!!.buildings["greenhouse"])
        g.reload();g.s=V6Engine.advance(g.s,g.now+60_000)
        assertEquals(2,g.s.v6!!.buildings["greenhouse"])
    }

    @Test fun freeExperienceAndFirstOpeningHaveDistinctOneTimeAndRepeatPrices() {
        val free=Game("free-experience")
        for(route in listOf("prologue","ch1","ch2")) {
            free.s=free.s.copy(v6=free.s.v6!!.copy(completedRoutes=setOf("prologue","ch1")))
            assertTrue(free.command("depart",route).result.accepted)
            assertEquals(0L,free.s.v5!!.energy.balanceUnits)
            assertTrue(free.command("adventure","abandon").result.accepted)
        }
        assertFalse(free.command("depart","prologue").result.accepted)
        val opening=Game("first-opening")
        opening.credit("verified-opening",7_200,7_200)
        opening.s=opening.s.copy(v6=opening.s.v6!!.copy(completedRoutes=setOf("prologue","ch1","ch2")))
        val initial=opening.s.v5!!.energy.balanceUnits
        assertTrue(opening.command("depart","ch3").result.accepted)
        assertEquals(initial-60*120,opening.s.v5!!.energy.balanceUnits)
        assertTrue(opening.command("adventure","abandon").result.accepted)
        opening.reload()
        assertTrue(opening.command("depart","ch3").result.accepted)
        assertEquals(initial-90*120,opening.s.v5!!.energy.balanceUnits)
        println("V6_ECONOMY_PHASE freeFirstDepartures=3 freeEnergySpent=0 firstCh3Energy=60 repeatCh3Energy=30 verifiedMinutes=120 remainingEnergy=${opening.s.v5!!.energy.balanceUnits/120}")
    }
}
