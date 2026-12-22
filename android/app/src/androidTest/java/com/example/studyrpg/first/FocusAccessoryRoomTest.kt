package com.example.studyrpg.first

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.studyrpg.core.database.*
import com.example.studyrpg.core.model.*
import com.example.studyrpg.core.protocol.*
import com.example.studyrpg.expedition.core.ExpeditionContent
import com.example.studyrpg.expedition.runtime.*
import com.example.studyrpg.feature.device.*
import com.example.studyrpg.feature.tasks.TaskRepository
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Real on-device SQLite + atomic game store; transport fixture never accesses Bluetooth. */
@RunWith(AndroidJUnit4::class)
class FocusAccessoryRoomTest {
    private val json = StudyPalProtocol.json
    private val identity = DeviceIdentity("room-test-device", "room-test-world", 1)
    private inner class Wire : DeviceGateway {
        var ack = 0L
        fun hello() = DeviceHello(protocolMinor=1,firmwareVersion="fixture",rulesVersion=6,contentVersion=1,assetVersion=1,
            deviceId=identity.deviceId,worldId=identity.worldId,worldEpoch=1,worldRevision=1,lastEventSeq=1,
            firstAvailableEventSeq=ack+1,worldMode="FOCUS_V1",capabilities=DeviceCapabilities(timer=true,screen=true,
                transactionalTaskQueue=true,focusAccessory=true,maxTaskItems=50))
        override val connection = MutableStateFlow(DeviceConnection(ConnectionPhase.READY,hello(),true,true))
        override val messages = emptyFlow<ProtocolEnvelope>()
        override suspend fun scan() = emptyList<DiscoveredDevice>()
        override suspend fun connect(deviceId:String) {}
        override suspend fun disconnect() {}
        override fun confirmIdentity(identity:DeviceIdentity) {}
        override fun clearIdentityConfirmation() {}
        override suspend fun exchange(request:ProtocolEnvelope):ProtocolEnvelope {
            val type:String
            val payload:JsonElement
            when(request.type) {
                "HELLO" -> { type="HELLO_RESULT";payload=json.encodeToJsonElement(hello()) }
                "GET_EVENTS" -> {
                    type="EVENTS_PAGE"
                    val session=FocusSession("room-session",identity.deviceId,identity.worldId,occurrenceId="occ",taskId="task",
                        taskTitle="真实数据库任务",listName="测试",plannedSeconds=60,effectiveSeconds=60,committedEffectiveSeconds=60,
                        lockMode=LockMode.UNLOCKED,endReason=SessionEndReason.TARGET_REACHED,rulesVersion=6,settled=true,
                        segments=listOf(FocusSegment("room-session:0",0,60,localDate="2026-09-22")))
                    val event=DeviceEvent("room-event",1,identity.worldId,1,1,"FOCUS_SESSION_COMMITTED",session.sessionId,rulesVersion=6,
                        payload=buildJsonObject { put("session",json.encodeToJsonElement(session)) })
                    payload=json.encodeToJsonElement(DeviceEventPage(1,1,listOf(event),false,1))
                }
                "ACK_EVENTS" -> { type="ACK_RESULT";ack=request.payload.getValue("throughSeq").jsonPrimitive.long;payload=json.encodeToJsonElement(FocusAckResult(ack,ack+1,0)) }
                else -> error("Unexpected ${request.type}")
            }
            return request.copy(type=type,deviceId=identity.deviceId,worldId=identity.worldId,worldEpoch=1,payload=payload.jsonObject)
        }
    }
    private inner class Fixture {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val name="accessory-test-${UUID.randomUUID()}.db"
        val directory=File(context.cacheDir,"accessory-test-${UUID.randomUUID()}")
        var db=Room.databaseBuilder(context,StudyDatabase::class.java,name).build()
        val content=ExpeditionContent.parse(context.assets.open(ExpeditionContent.ASSET_PATH).bufferedReader().use { it.readText() })
        var device=ExpeditionDevice(content,AtomicExpeditionStore(directory),ManualExpeditionClock(),"expedition-first","controller")
        val wire=Wire()
        suspend fun prepare() {
            val sync=SyncStore(db);val controller=sync.initialize()
            sync.bind(DeviceBindingEntity(identity.deviceId,identity.worldId,1,controller))
            db.dao().putList(TaskListEntity("list","测试"))
            db.dao().putNode(TaskNodeEntity("task","list",title="真实数据库任务"))
            db.dao().putOccurrence(TaskOccurrenceEntity("occ","task",titleSnapshot="真实数据库任务",listNameSnapshot="测试"))
        }
        fun coordinator():FocusAccessorySyncCoordinator {
            val tasks=TaskRepository(db,queueCompletionRewards=false)
            return FocusAccessorySyncCoordinator(wire,db,tasks,RoomSyncAdapter(db,tasks),device)
        }
        fun reopen() {
            db.close();db=Room.databaseBuilder(context,StudyDatabase::class.java,name).build()
            device=ExpeditionDevice(content,AtomicExpeditionStore(directory),ManualExpeditionClock(),"expedition-first","controller")
        }
        suspend fun verify() {
            assertEquals(60L,device.state.snapshot.v5!!.study.totalEffectiveSeconds)
            assertEquals(1L,wire.ack)
            assertEquals(1,db.dao().events().size);assertEquals(1,db.dao().sessions().size);assertEquals(1,db.dao().segments().size)
            assertEquals(1L,db.dao().cursor(identity.worldId,1)!!.contiguousEventSeq)
            assertEquals("1",db.dao().meta("focusAccessoryAppliedSeq:${identity.deviceId}:1"))
            assertEquals("OPEN",db.dao().occurrence("occ")!!.status)
        }
        fun close() { db.close();context.deleteDatabase(name);directory.deleteRecursively() }
    }
    @Test fun persistedPageAndAtomicCreditSurviveDatabaseAndGameReopen()=runBlocking {
        val f=Fixture();try { f.prepare();f.coordinator().pullAndCreditEvents();f.verify();f.reopen();repeat(3){f.coordinator().pullAndCreditEvents()};f.verify() } finally { f.close() }
    }
    @Test fun metadataTransactionFailureReplaysWithoutExtraCredit()=runBlocking {
        val f=Fixture();try {
            f.prepare()
            f.db.openHelper.writableDatabase.execSQL("CREATE TRIGGER fail_meta BEFORE INSERT ON metadata WHEN NEW.`key` LIKE 'focusAccessoryAppliedSeq:%' BEGIN SELECT RAISE(ABORT, 'injected metadata failure'); END")
            try { f.coordinator().pullAndCreditEvents();fail("Expected metadata failure") } catch (_:android.database.SQLException) {}
            assertEquals(60L,f.device.state.snapshot.v5!!.study.totalEffectiveSeconds);assertEquals(0L,f.wire.ack)
            assertNull(f.db.dao().meta("focusAccessoryAppliedSeq:${identity.deviceId}:1"))
            f.db.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_meta")
            f.reopen();f.coordinator().pullAndCreditEvents();f.verify()
        } finally { f.close() }
    }
    @Test fun sqliteEventFailureRollsBackBeforeAnyCreditOrAck()=runBlocking {
        val f=Fixture();try {
            f.prepare()
            f.db.openHelper.writableDatabase.execSQL("CREATE TRIGGER fail_event BEFORE INSERT ON device_events BEGIN SELECT RAISE(ABORT, 'injected event failure'); END")
            try { f.coordinator().pullAndCreditEvents();fail("Expected event failure") } catch (_:android.database.SQLException) {}
            assertEquals(0L,f.device.state.snapshot.v5!!.study.totalEffectiveSeconds);assertEquals(0L,f.wire.ack)
            assertTrue(f.db.dao().events().isEmpty());assertTrue(f.db.dao().sessions().isEmpty());assertTrue(f.db.dao().segments().isEmpty())
            f.db.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_event")
            f.coordinator().pullAndCreditEvents();f.verify()
        } finally { f.close() }
    }
}
