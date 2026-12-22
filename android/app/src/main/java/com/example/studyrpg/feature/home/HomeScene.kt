package com.example.studyrpg.feature.home

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.example.studyrpg.core.game.GameContent
import com.example.studyrpg.core.model.WorldSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt
import kotlin.math.cos
import kotlin.math.sin

@Serializable private data class AssetManifest(val assets: List<AssetEntry>)
@Serializable data class AssetEntry(val assetId: String, val width: Int, val height: Int, val anchorX: Float, val anchorY: Float, val file: String)
internal fun partnerStageLabel(stage: Int) = listOf("初遇", "熟悉", "默契", "同行")[stage.coerceIn(0, 3)]
data class SceneArt(val images: Map<String, ImageBitmap>, val entries: Map<String, AssetEntry>) {
    companion object {
        suspend fun load(context: Context): SceneArt = withContext(Dispatchers.IO) {
            val manifest = context.assets.open("assets_manifest.v1.json").bufferedReader().use { Json { ignoreUnknownKeys = true }.decodeFromString<AssetManifest>(it.readText()) }
            SceneArt(manifest.assets.associate { entry -> entry.assetId to context.assets.open(entry.file).use { BitmapFactory.decodeStream(it).asImageBitmap() } }, manifest.assets.associateBy { it.assetId })
        }
    }
}

@Composable fun HomeScene(world: WorldSnapshot, content: GameContent, art: SceneArt?, lowMotion: Boolean,
    modifier: Modifier = Modifier, action: String? = null, onSelect: (String) -> Unit = {}) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value
    val animate = !lowMotion && lifecycle.isAtLeast(Lifecycle.State.STARTED)
    val frame by produceState(0, animate) { if (animate) while (true) { delay(250); value = (value + 1) % 4 } else value = 0 }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    // These are display-only transitions observed from confirmed harvest counters.
    // Opening the page never creates a harvest or changes the world checkpoint.
    var seenPlants by remember(world.worldId, world.worldEpoch) { mutableStateOf(world.plants.associateBy { it.plotId }) }
    var bloomingPlants by remember(world.worldId, world.worldEpoch) { mutableStateOf(emptyMap<String, String>()) }
    var bloomGeneration by remember(world.worldId, world.worldEpoch) { mutableIntStateOf(0) }
    LaunchedEffect(world.worldId, world.worldEpoch, world.plants) {
        val harvested = world.plants.mapNotNull { plant ->
            val previous = seenPlants[plant.plotId]
            val count = plant.harvests - (previous?.harvests ?: 0)
            if (count > 0) plant.plotId to (if (count == 1L && previous != null) previous.plantId else plant.plantId) else null
        }.toMap()
        seenPlants = world.plants.associateBy { it.plotId }
        if (harvested.isNotEmpty()) {
            bloomingPlants = bloomingPlants + harvested
            bloomGeneration++
        }
    }
    LaunchedEffect(world.worldId, world.worldEpoch, bloomGeneration, lowMotion) {
        if (bloomGeneration > 0) {
            // Low motion holds a still mature plant longer; it never flashes or moves.
            delay(if (lowMotion) 5_000 else 2_200)
            bloomingPlants = emptyMap()
        }
    }
    val anchors = remember { mapOf("habitat" to Offset(160f, 210f), "greenhouse" to Offset(370f, 190f), "workshop" to Offset(560f, 235f), "beacon" to Offset(690f, 145f)) }
    Box(modifier) {
        Canvas(Modifier.fillMaxSize().semantics { contentDescription = "星芽基地，${world.partnerName}，伙伴阶段${partnerStageLabel(world.partnerStage)}，${world.plants.size} 个种植位，累计学习 ${world.totalEffectiveSeconds / 60} 分钟，已自动收获 ${world.harvestCount} 轮。${if (bloomingPlants.isNotEmpty()) "植物已经成熟并自动入库，正在展示盛放。" else ""}可通过下方按钮建设与布置。" }
            .pointerInput(zoom, pan) {
                detectTapGestures { tap ->
                    val scale = size.width / 800f
                    val point = (tap - Offset(size.width / 2f, size.height / 2f) - pan) / zoom + Offset(size.width / 2f, size.height / 2f)
                    val logical = point / scale
                    val hit = anchors.entries.firstOrNull { (_, p) -> logical.x in p.x - 85..p.x + 85 && logical.y in p.y - 145..p.y + 8 }
                    if (hit != null) onSelect(hit.key) else if (logical.x in 430f..510f && logical.y in 215f..300f) onSelect("partner")
                }
            }.pointerInput(Unit) { detectTransformGestures { _, delta, factor, _ -> zoom = (zoom * factor).coerceIn(1f, 2.5f); pan = if (zoom == 1f) Offset.Zero else Offset((pan.x + delta.x).coerceIn(-size.width * .45f, size.width * .45f), (pan.y + delta.y).coerceIn(-size.height * .35f, size.height * .35f)) } }) {
            if (art == null) return@Canvas
            val factor = size.width / 800f
            withTransform({ translate(pan.x, pan.y); scale(zoom, zoom, center); scale(factor, factor, Offset.Zero) }) {
                fun sprite(id: String, x: Float, y: Float, fallback: String? = null, maximumHeight: Float? = null) {
                    val resolved = if (art.images.containsKey(id)) id else fallback ?: return
                    val entry = art.entries[resolved] ?: return
                    val assetScale = maximumHeight?.let { (it / entry.height).coerceAtMost(1f) } ?: 1f
                    drawImage(art.images.getValue(resolved), dstOffset = IntOffset((x - entry.anchorX * assetScale).roundToInt(), (y - entry.anchorY * assetScale).roundToInt()),
                        dstSize = IntSize((entry.width * assetScale).roundToInt(), (entry.height * assetScale).roundToInt()))
                }
                sprite("background.base", 0f, 0f)
                anchors.forEach { (id, p) -> sprite("building.$id.level${world.buildings[id] ?: 0}", p.x, p.y, "building.$id.level0", maximumHeight = if (id == "beacon") 140f else null) }
                world.plants.forEachIndexed { index, plant ->
                    val rule = content.catalog.plants.firstOrNull { it.id == plant.plantId }
                    val progress = if (rule == null) 0 else (plant.progressSeconds * 100 / rule.cycleSeconds).toInt()
                    val bloomingPlant = bloomingPlants[plant.plotId]
                    val stage = if (bloomingPlant != null) 3 else content.rules.plantStagePercentages.indexOfLast { progress >= it }.coerceIn(0, 3)
                    sprite("plant.${bloomingPlant ?: plant.plantId}.stage$stage", 278f + index * 70f, 305f, "plant.light_sprout.stage0")
                }
                world.placements.forEach { placement ->
                    val item = world.inventory.firstOrNull { it.instanceId == placement.instanceId }
                    val definition = content.catalog.items.firstOrNull { it.id == item?.itemId }
                    val rotated = placement.rotation % 180 != 0
                    val columns = if (rotated) definition?.height ?: 1 else definition?.width ?: 1
                    val rows = if (rotated) definition?.width ?: 1 else definition?.height ?: 1
                    val x = 80f + (placement.gridX + columns / 2f) * 64
                    val y = 320f + (placement.gridY + rows) * 40
                    if (item != null) rotate(placement.rotation.toFloat(), Offset(x, y - rows * 20f)) { sprite("decor.${item.itemId}", x, y, "decor.planter") }
                }
                val motion = if (bloomingPlants.isNotEmpty()) "celebrate" else action ?: when { world.build != null -> "build"; world.craft != null -> "care"; else -> "idle" }
                val partnerId = world.partnerOutfit?.let { "partner.$it" } ?: "partner.$motion.$frame"
                val partnerStage = world.partnerStage.coerceIn(0, 3)
                val stageColor = when (partnerStage) { 1 -> Color(0xFF71B6A7); 2 -> Color(0xFFD1A966); else -> Color(0xFFA997CA) }
                if (partnerStage > 0) {
                    drawOval(stageColor.copy(alpha = .20f), Offset(435f, 281f), Size(70f, 18f))
                    if (partnerStage >= 2) drawCircle(stageColor.copy(alpha = .25f), 39f, Offset(470f, 250f), style = Stroke(1.4f))
                }
                sprite(partnerId, 470f, 291f, "partner.idle.0")
                if (partnerStage > 0) {
                    // A fixed stage insignia stays visible with every action and equipped outfit.
                    val badge = Offset(505f, 254f)
                    drawCircle(Color(0xFFF3F2E7), 10f, badge)
                    drawCircle(stageColor, 10f, badge, style = Stroke(1.7f))
                    if (partnerStage == 1) drawCircle(stageColor, 4f, badge)
                    else if (partnerStage == 2) {
                        val diamond = Path().apply { moveTo(badge.x, badge.y - 6); lineTo(badge.x + 5, badge.y); lineTo(badge.x, badge.y + 6); lineTo(badge.x - 5, badge.y); close() }
                        drawPath(diamond, stageColor)
                    } else {
                        val star = Path().apply {
                            repeat(10) { index ->
                                val angle = -Math.PI / 2 + index * Math.PI / 5
                                val radius = if (index % 2 == 0) 6.5f else 3f
                                val point = badge + Offset(cos(angle).toFloat() * radius, sin(angle).toFloat() * radius)
                                if (index == 0) moveTo(point.x, point.y) else lineTo(point.x, point.y)
                            }
                            close()
                        }
                        drawPath(star, stageColor)
                    }
                }
            }
        }
        if (art == null) CircularProgressIndicator(Modifier.size(28.dp).align(androidx.compose.ui.Alignment.Center))
        if (zoom > 1.05f) TextButton(onClick = { zoom = 1f; pan = Offset.Zero }, modifier = Modifier.align(androidx.compose.ui.Alignment.TopEnd)) { Text("回到全景") }
    }
}
