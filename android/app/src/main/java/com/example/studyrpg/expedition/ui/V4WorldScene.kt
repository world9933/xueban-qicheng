package com.example.studyrpg.expedition.ui

import android.graphics.BitmapFactory
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.studyrpg.expedition.core.*
import kotlin.math.sin

internal val V4Background = Color(0xFF0B1624)
internal val V4Surface = Color(0xFF152638)
internal val V4Line = Color(0xFF2B4557)
internal val V4Teal = Color(0xFF81E6CA)
internal val V4Text = Color(0xFFE7F0F4)
internal val V4Muted = Color(0xFF9AAEBD)

/** The landscape is scenery only. Every facility, plant, rover and companion below reflects state. */
@Composable
fun V4WorldScene(snapshot: ExpeditionSnapshot, modifier: Modifier = Modifier, reduceMotion: Boolean = false,
                 onFacility: ((String) -> Unit)? = null) {
    val context = LocalContext.current
    val backdrop = remember {
        listOf("art/v4/base_landscape.webp", "art/v4/base_landscape.png").firstNotNullOfOrNull { path ->
            runCatching { context.assets.open(path).use { BitmapFactory.decodeStream(it)?.asImageBitmap() } }.getOrNull()
        }
    }
    val phase = if (reduceMotion) 0f else {
        val transition = rememberInfiniteTransition(label = "基地生活")
        val value by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(9000, easing = LinearEasing)), label = "伙伴巡视")
        value
    }
    val workshop = "workshop" in snapshot.base.facilities
    val workshopLit = workshop || "workshop_lights" in snapshot.base.facilities
    val greenhouse = "greenhouse" in snapshot.base.facilities
    val signal = "signal" in snapshot.base.facilities
    val restored = "tower" in snapshot.base.facilities
    val rescued = "yaya" in snapshot.base.companions
    val maintenance = "maintenance" in snapshot.base.companions
    val nameplate = Equipment.NAMEPLATE in snapshot.ownedEquipment
    Box(modifier.fillMaxWidth().aspectRatio(5f / 3f).testTag("V4WorldScene")) {
        Canvas(Modifier.fillMaxSize().semantics { contentDescription =
            "星芽基地。工坊${if (workshop) "升降架已启用" else "等待修复"}。温室${if (greenhouse) "已恢复第二处培育位" else "一处培育位"}。信号站${if (signal) "地图投影已开启" else "等待天线"}。${if (rescued) "芽芽在基地巡视。" else "芽芽等待救援。"}${if (maintenance) "维护机器人正在照料温室。" else ""}${if (nameplate) "启程纪念铭牌已陈列。" else ""}车辆${equipmentName(snapshot.equipped)}。" }) {
            scale(size.width / 800f, size.height / 480f, Offset.Zero) {
                if (backdrop != null) drawImage(backdrop, dstOffset = IntOffset.Zero, dstSize = IntSize(800,480))
                else drawLandscape()
                // Facilties have independent footprint anchors; layout is stable as they are restored.
                facilityPad(170f,206f, workshop); facilityPad(610f,209f, greenhouse)
                facilityPad(628f,377f, signal); facilityPad(174f,386f, rescued)
                drawWorkshop(172f,209f, workshop, workshopLit, phase)
                drawGreenhouse(609f,212f, greenhouse, snapshot, phase)
                drawSignalStation(622f,365f,signal,restored,phase)
                drawHabitat(171f,370f,rescued,phase)
                val paintId = snapshot.base.equippedCosmetics["vehicle"].orEmpty()
                if (paintId.isNotBlank()) drawOval(cosmeticTint(paintId).copy(alpha = .25f), Offset(322f,282f), Size(158f,50f))
                drawRover(398f,279f,1.05f,"POWER" in snapshot.milestones,"TRACKS" in snapshot.milestones,"ANTENNA" in snapshot.milestones,snapshot.equipped == Equipment.SEARCHLIGHT,snapshot.equipped == Equipment.RACK,bodyTint=cosmeticTint(paintId))
                if (paintId.isNotBlank()) drawRoundRect(cosmeticTint(paintId),Offset(350f,261f),Size(22f,8f),CornerRadius(3f))
                if (rescued) {
                    val walk = sin(phase * 6.283f)
                    drawRobot(311f + walk * 29f,360f + sin(phase * 12.566f) * 3,33f, celebrating = restored)
                    val companion = snapshot.base.equippedCosmetics["companion"].orEmpty()
                    when(companion){
                        "companion_scarf"->{drawRoundRect(Amber,Offset(296f+walk*29f,365f),Size(31f,6f),CornerRadius(3f));drawLine(Amber,Offset(325f+walk*29f,367f),Offset(337f+walk*29f,377f),6f)}
                        "companion_goggles"->{drawRoundRect(Amber,Offset(299f+walk*29f,352f),Size(25f,10f),CornerRadius(3f),style=Stroke(3f));drawLine(Amber,Offset(311f+walk*29f,352f),Offset(311f+walk*29f,362f),2f)}
                        "companion_star"->{drawCircle(Color(0xFFCAB6FF),7f,Offset(311f+walk*29f,371f));drawLine(Color(0xFFCAB6FF),Offset(300f+walk*29f,367f),Offset(321f+walk*29f,374f),3f)}
                    }
                }
                if (maintenance) drawRobot(535f, 253f + sin(phase * 6.283f)*12f, 25f, facing = 3)
                val decoration = snapshot.base.equippedCosmetics["base"].orEmpty()
                if (decoration.isNotBlank()) {
                    drawRoundRect(Color(0xFF34485D),Offset(384f,379f),Size(43f,35f),CornerRadius(6f))
                    when(decoration){
                        "base_hologram"->{drawRoundRect(V4Teal.copy(alpha=.28f),Offset(381f,336f),Size(49f,42f),CornerRadius(5f));repeat(3){i->drawLine(V4Teal,Offset(387f,345f+i*10),Offset(423f,345f+i*10),2f)}}
                        "base_beacon"->{drawTower(405f,380f,.45f,true,phase)}
                        else->{drawCircle(Amber,14f,Offset(405f,376f));drawCircle(Amber.copy(alpha=.15f),25f,Offset(405f,376f))}
                    }
                }
                if(restored) repeat(10) { n -> drawCircle(Amber,2.5f,Offset(222f+n*36f,431f)) }
                if(nameplate) drawNameplate(410f,442f)
                sceneLabel("工坊", 172f, 237f, if(workshop) "动力 / 牵引已恢复" else "等待长途动力")
                sceneLabel("温室",609f,243f,if(greenhouse) "双培育位已启用" else "新的生命在这里")
                sceneLabel("伙伴生活区",171f,433f,if(rescued) "芽芽已回家" else "等待救援")
                sceneLabel("信号站",623f,434f,if(restored) "远方已回应" else if(signal) "地图投影在线" else "等待定向天线")
            }
        }
        if (onFacility != null) BoxWithConstraints(Modifier.fillMaxSize()) {
            listOf(Triple("workshop", .065f, .12f),Triple("greenhouse",.61f,.12f),
                Triple("companions",.065f,.59f),Triple("signal",.65f,.56f)).forEach { (id,x,y) ->
                Box(Modifier.offset(maxWidth*x,maxHeight*y).width(maxWidth*.27f).height(maxHeight*.32f)
                    .clickable { onFacility(id) }.testTag("V4Facility-$id")
                    .semantics { contentDescription = when(id) { "workshop"->"查看工坊";"greenhouse"->"查看温室";"signal"->"查看信号站";else->"查看伙伴生活区" } })
            }
        }
    }
}

private fun DrawScope.drawNameplate(x:Float,y:Float) = translate(x,y) {
    drawOval(Color.Black.copy(alpha=.32f),Offset(-67f,-3f),Size(134f,18f))
    drawRoundRect(Color(0xFF465B6A),Offset(-57f,-9f),Size(114f,15f),CornerRadius(4f))
    drawRoundRect(Brush.verticalGradient(listOf(Color(0xFFE9D292),Color(0xFFAD854C)),startY=-46f,endY=-7f),Offset(-60f,-46f),Size(120f,39f),CornerRadius(6f))
    drawRoundRect(Color(0xFF574A34),Offset(-55f,-41f),Size(110f,29f),CornerRadius(3f),style=Stroke(1.4f))
    drawCircle(Color(0xFF7B633C),2f,Offset(-49f,-27f));drawCircle(Color(0xFF7B633C),2f,Offset(49f,-27f))
    gameText("启程纪念",-35f,-23f,17f,Color(0xFF3E392D),true,76f)
}

private fun DrawScope.drawLandscape() {
    drawRect(Brush.verticalGradient(listOf(Color(0xFF10233B),Color(0xFF214450),Color(0xFF1C3442))))
    repeat(40) { n -> drawCircle(Color(0xFFB9DDE2).copy(alpha=.3f),if(n%5==0)1.8f else .8f,Offset((n*137%790).toFloat(),(n*41%106).toFloat())) }
    val hills = Path().apply { moveTo(0f,122f);lineTo(98f,76f);lineTo(184f,105f);lineTo(312f,66f);lineTo(442f,112f);lineTo(592f,75f);lineTo(800f,132f);lineTo(800f,200f);lineTo(0f,200f);close() }
    drawPath(hills,Color(0xFF284C59))
    drawOval(Color(0xFF304B55),Offset(31f,131f),Size(744f,340f))
    drawOval(Color(0xFF44616A),Offset(36f,124f),Size(738f,330f))
    drawOval(Color(0xFF2B404C),Offset(325f,227f),Size(159f,123f),style=Stroke(3f))
    for(n in 0..3) { drawLine(Color(0xFF7ABCAA).copy(alpha=.3f),Offset(240f+n*60f,176f),Offset(206f+n*92f,421f),2f) }
    listOf(Offset(69f,308f),Offset(728f,323f),Offset(474f,178f)).forEach{ p-> drawCircle(Color(0xFF2B594D),20f,p);drawCircle(Color(0xFF3B6B55),14f,p+Offset(0f,-10f)) }
}
private fun DrawScope.facilityPad(x:Float,y:Float,active:Boolean) {
    drawOval(Color.Black.copy(alpha=.22f),Offset(x-93f,y-22f),Size(186f,58f))
    drawOval(Color(0xFF293E4B),Offset(x-90f,y-26f),Size(180f,49f))
    drawOval(if(active)V4Teal.copy(alpha=.5f) else V4Line,Offset(x-89f,y-28f),Size(178f,49f),style=Stroke(2f))
}
private fun DrawScope.drawWorkshop(x:Float,y:Float,active:Boolean,lit:Boolean,phase:Float) = translate(x,y) {
    drawRoundRect(Brush.verticalGradient(listOf(Color(0xFF658395),Color(0xFF344A60)),startY=-85f,endY=14f),Offset(-78f,-85f),Size(157f,99f),CornerRadius(10f))
    drawRoundRect(Brush.verticalGradient(listOf(Color(0xFFB1C5CE),Color(0xFF607E91)),startY=-95f,endY=-76f),Offset(-82f,-95f),Size(165f,19f),CornerRadius(7f))
    drawLine(Color(0xFFCAE2E3).copy(alpha=.65f),Offset(-73f,-91f),Offset(73f,-91f),2f)
    drawRoundRect(Color(0xFF213446),Offset(-73f,9f),Size(150f,12f),CornerRadius(3f))
    repeat(4){i->drawLine(Color(0xFF8CA6B5).copy(alpha=.55f),Offset(55f,-46f+i*11f),Offset(69f,-46f+i*11f),2f)}
    drawRoundRect(Color(0xFF101E2E),Offset(-43f,-69f),Size(88f,82f),CornerRadius(4f))
    drawRect(Color(0xFF466374),Offset(-71f,-66f),Size(20f,48f))
    repeat(3){ drawLine(if(lit)V4Teal else V4Line,Offset(-69f,-56f+it*14f),Offset(-56f,-56f+it*14f),3f) }
    if(active) {
        drawLine(Amber,Offset(-34f,-6f),Offset(-34f,-62f),5f);drawLine(Amber,Offset(35f,-6f),Offset(35f,-62f),5f)
        drawLine(Color(0xFF94AEBB),Offset(-39f,-11f),Offset(40f,-11f),7f)
        drawLine(Amber,Offset(-34f,-62f),Offset(35f,-62f),5f)
        drawCircle(V4Teal,4f,Offset(55f,-58f)); drawLine(Color(0xFFADCBD1),Offset(53f,-38f),Offset(65f,-48f),3f)
    } else {
        drawLine(Color(0xFF7A6860),Offset(-39f,-14f),Offset(28f,-53f),7f)
        drawLine(Color(0xFF7A6860),Offset(-35f,-56f),Offset(35f,-10f),7f)
    }
    drawLine(if(lit)Amber else V4Line,Offset(-49f,-84f),Offset(48f,-84f),4f)
}
private fun DrawScope.drawGreenhouse(x:Float,y:Float,active:Boolean,s:ExpeditionSnapshot,phase:Float) = translate(x,y) {
    val glass = Path().apply{moveTo(-84f,0f);lineTo(-84f,-50f);cubicTo(-74f,-113f,71f,-112f,84f,-50f);lineTo(84f,0f);close()}
    drawPath(glass,Brush.verticalGradient(listOf(Color(0xFFA1E4E1).copy(alpha=.55f),Color(0xFF28595F).copy(alpha=.75f)),startY=-100f,endY=0f));drawPath(glass,Color(0xFF8FAFC0),style=Stroke(4f))
    drawArc(Color(0xFFD0F4F1).copy(alpha=.38f),190f,130f,false,Offset(-73f,-93f),Size(145f,111f),style=Stroke(3f))
    drawLine(Color(0xFF99B8C1),Offset(0f,-93f),Offset(0f,0f),3f)
    drawLine(Color(0xFF6E97A6),Offset(-78f,-49f),Offset(78f,-49f),3f)
    drawRoundRect(Color(0xFF3F5964),Offset(-91f,-1f),Size(182f,18f),CornerRadius(5f))
    repeat(if(active)2 else 1) { index ->
        val slot=s.base.plantSlots.singleOrNull{it.slot==index}
        val xx=if(active) -40f+index*78f else 0f
        drawRoundRect(Color(0xFF9B8066),Offset(xx-25f,-13f),Size(50f,18f),CornerRadius(4f))
        if(slot!=null) {
            val progress=slot.growthSeconds.toFloat()/(V4Content.plants.firstOrNull{it.id==slot.plantId}?.requiredSeconds?:1).coerceAtLeast(1)
            val height=16f+progress.coerceIn(0f,1f)*44f
            drawLine(Color(0xFF6BAD88),Offset(xx,-13f),Offset(xx,-height),4f)
            when(slot.plantId){
                "glow_moss"->{drawOval(Color(0xFF77C7A3),Offset(xx-23f,-height*.65f),Size(47f,height*.6f));repeat(3){i->drawCircle(V4Teal,3f,Offset(xx-13f+i*13f,-height*.58f))}}
                "echo_fern"->{repeat(3){i->drawOval(Color(0xFF77C7A3),Offset(xx-22f,-height+8+i*12),Size(22f,8f));drawOval(Color(0xFFA1D68B),Offset(xx+1f,-height+12+i*12),Size(22f,8f))}}
                else->{drawOval(Color(0xFF77C7A3),Offset(xx-24f,-height+6),Size(26f,13f));drawOval(Color(0xFFA1D68B),Offset(xx+1f,-height+15),Size(25f,12f))}
            }
            if(progress>=1f) {drawCircle(if(slot.plantId=="star_flower")Color(0xFFCBB4FF) else Amber,9f,Offset(xx,-height));drawCircle(Amber.copy(alpha=.14f),17f,Offset(xx,-height))}
        } else { drawCircle(V4Teal.copy(alpha=.5f),3f,Offset(xx,-21f));drawLine(V4Teal,Offset(xx-5f,-21f),Offset(xx+5f,-21f),1.5f) }
    }
}
private fun DrawScope.drawSignalStation(x:Float,y:Float,active:Boolean,restored:Boolean,phase:Float) = translate(x,y) {
    drawRoundRect(Color(0xFF3C536A),Offset(-47f,-33f),Size(93f,56f),CornerRadius(9f))
    drawTower(23f,-27f,.69f,restored,phase)
    drawRoundRect(Color(0xFF162C40),Offset(-35f,-21f),Size(38f,28f),CornerRadius(4f))
    if(active) {
        val beam=Path().apply{moveTo(-46f,-29f);lineTo(-67f,-99f);lineTo(5f,-99f);lineTo(-14f,-29f);close()}
        drawPath(beam,V4Teal.copy(alpha=.12f));drawRoundRect(V4Teal.copy(alpha=.24f),Offset(-70f,-103f),Size(83f,58f),CornerRadius(5f))
        for(i in 0..2)drawLine(V4Teal.copy(alpha=.7f),Offset(-62f,-90f+i*15),Offset(1f,-90f+i*15),1.5f)
        drawCircle(Amber,4f,Offset(-27f,-73f))
    }
}
private fun DrawScope.drawHabitat(x:Float,y:Float,active:Boolean,phase:Float) = translate(x,y) {
    drawRoundRect(Brush.verticalGradient(listOf(Color(0xFFB4C9CC),Color(0xFF678995)),startY=-60f,endY=12f),Offset(-72f,-60f),Size(139f,72f),CornerRadius(24f))
    drawLine(Color(0xFFE4F4EB).copy(alpha=.7f),Offset(-49f,-54f),Offset(40f,-54f),2f)
    drawRoundRect(Color(0xFF263B4A),Offset(-48f,-42f),Size(52f,30f),CornerRadius(8f))
    drawRoundRect(if(active)Color(0xFFBBA06F)else Color(0xFF344B58),Offset(18f,-41f),Size(29f,53f),CornerRadius(7f))
    drawLine(if(active)Amber else V4Line,Offset(-37f,-56f),Offset(31f,-56f),3f)
    if(active){drawCircle(Amber.copy(alpha=.17f),29f,Offset(-23f,-26f));drawLine(Amber,Offset(-41f,-26f),Offset(-7f,-26f),3f)}
    drawRoundRect(Color(0xFF5A7180),Offset(-28f,23f),Size(79f,13f),CornerRadius(4f))
}
private fun DrawScope.sceneLabel(name:String,x:Float,y:Float,detail:String) {
    drawRoundRect(V4Background.copy(alpha=.85f),Offset(x-94f,y-7f),Size(188f,46f),CornerRadius(8f))
    gameText(name,x-81f,y+10f,17f,V4Text,true,164f);gameText(detail,x-81f,y+29f,13f,V4Muted,maxWidth=164f)
}
internal fun cosmeticTint(id:String)=when {id.contains("teal",true)||id.contains("green",true)->V4Teal;id.contains("night",true)||id.contains("star",true)->Color(0xFFA7B4E5);else->Amber}
