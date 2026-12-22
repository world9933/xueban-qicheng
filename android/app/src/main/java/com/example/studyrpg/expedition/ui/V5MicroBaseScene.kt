package com.example.studyrpg.expedition.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.*

/** One camera, one material palette and one light direction for the whole mobile diorama. */
internal enum class V5BuildingStage { RUIN, AVAILABLE, FOUNDATION, FRAME, SHELL, POWERING, OPERATING }
internal data class V5SceneBuilding(val id:String,val title:String,val stage:V5BuildingStage,val level:Int=1,val progress:Float=0f,val highlighted:Boolean=false,val operatingLevel:Int=0)
internal data class V5ScenePlant(val species:String,val growth:Float,val plot:Int)
internal data class V5SceneCompanion(val id:String,val stage:Int=0,val selected:Boolean=false)
internal data class V5MicroSceneModel(
    val buildings:List<V5SceneBuilding>,val plants:List<V5ScenePlant> = emptyList(),
    val companions:List<V5SceneCompanion> = emptyList(),val vehiclePaint:Color=Color(0xFF76C8C0),
    val hasTracks:Boolean=false,val hasAntenna:Boolean=false,val revealId:String?=null,val lightsOn:Boolean=false,
    val nameplate:Boolean=false,val companionCosmetic:String?=null,val baseCosmetic:String?=null
)
private data class MicroSite(val id:String,val u:Float,val v:Float,val w:Float,val d:Float,val height:Float)
private val microSites=listOf(
    MicroSite("warp",.9f,.9f,2.1f,2.1f,2.3f),
    MicroSite("workshop",.65f,4.25f,2.55f,2.05f,1.55f),
    MicroSite("greenhouse",4.3f,.65f,2.35f,2.1f,1.5f),
    MicroSite("signal",5.45f,3.85f,1.95f,1.7f,2.5f),
    MicroSite("companions",3.8f,5.45f,1.95f,1.85f,1.3f)
)
private fun iso(u:Float,v:Float,z:Float=0f)=Offset(400f+(u-v)*43f,75f+(u+v)*25f-z*36f)
private val microMint=Color(0xFF86E8CD)
private val microGold=Color(0xFFE9BB70)
private val microSteel=Color(0xFF668697)
private val microPale=Color(0xFFB4CED0)
private val microDeep=Color(0xFF243B4C)
private fun Color.lit(factor:Float)=Color((red*factor).coerceIn(0f,1f),(green*factor).coerceIn(0f,1f),(blue*factor).coerceIn(0f,1f),alpha)

@Composable internal fun V5MicroBaseScene(model:V5MicroSceneModel,modifier:Modifier=Modifier,lowMotion:Boolean=false,onBuilding:(String)->Unit={}){
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var resumed by remember(lifecycle){mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))}
    DisposableEffect(lifecycle){
        val observer=LifecycleEventObserver{_,_->resumed=lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)}
        lifecycle.addObserver(observer);onDispose{lifecycle.removeObserver(observer)}
    }
    val phase=if(lowMotion||!resumed)0f else {
        val transition=rememberInfiniteTransition(label="微缩基地生活")
        val value by transition.animateFloat(0f,1f,infiniteRepeatable(tween(10000,easing=LinearEasing)),label="基地活动")
        value
    }
    BoxWithConstraints(modifier.fillMaxWidth().aspectRatio(4f/3f).testTag("V5MicroBaseScene")){
        Canvas(Modifier.fillMaxSize().semantics{contentDescription="星芽微缩基地。"+model.buildings.joinToString("。"){"${it.title}：${stageLabel(it.stage)}"}+"。${model.companions.size}位伙伴在基地。"}){
            scale(size.width/800f,size.height/600f,Offset.Zero){drawMicroWorld(model,phase)}
        }
        microSites.forEach{site->
            val building=model.buildings.firstOrNull{it.id==site.id}?:return@forEach
            val bounds=microBounds(site)
            Box(Modifier.offset(maxWidth*(bounds.left/800f),maxHeight*(bounds.top/600f))
                .width(maxWidth*(bounds.width/800f)).height(maxHeight*(bounds.height/600f))
                .clickable{onBuilding(building.id)}.testTag("V5Building-${building.id}")
                .semantics{contentDescription="${building.title}，${stageLabel(building.stage)}，查看项目"})
        }
    }
}
private fun microBounds(site:MicroSite):Rect{
    val points=listOf(iso(site.u,site.v,site.height),iso(site.u+site.w,site.v,site.height),iso(site.u,site.v+site.d),iso(site.u+site.w,site.v+site.d))
    return Rect(points.minOf{it.x}-9f,points.minOf{it.y}-15f,points.maxOf{it.x}+9f,points.maxOf{it.y}+13f)
}
private fun stageLabel(stage:V5BuildingStage)=when(stage){
    V5BuildingStage.RUIN->"等待蓝图";V5BuildingStage.AVAILABLE->"待建投影";V5BuildingStage.FOUNDATION->"地基施工";
    V5BuildingStage.FRAME->"框架施工";V5BuildingStage.SHELL->"安装外壳";V5BuildingStage.POWERING->"接通能源";V5BuildingStage.OPERATING->"正在运行"
}
private fun DrawScope.drawMicroWorld(model:V5MicroSceneModel,phase:Float){
    drawRect(Brush.verticalGradient(listOf(Color(0xFF0B1829),Color(0xFF142D3B),Color(0xFF102331)),endY=600f),size=Size(800f,600f))
    repeat(33){i->drawCircle(Color(0xFFB2D4DC).copy(alpha=.13f+(i%4)*.045f),if(i%6==0)1.8f else .8f,Offset((i*139%780+10).toFloat(),(i*53%230+15).toFloat()))}
    // Raised island edge and every building use the exact same projection.
    microBox(-.18f,-.18f,8.35f,8.35f,-.55f,.52f,Color(0xFF314B5A))
    microQuad(listOf(iso(0f,0f),iso(8f,0f),iso(8f,8f),iso(0f,8f)),Color(0xFF516B72))
    for(u in 0..7)for(v in 0..7){
        val tone=if((u+v)%3==0)Color(0xFF5B777B)else Color(0xFF526C73)
        microQuad(listOf(iso(u+.04f,v+.04f),iso(u+.96f,v+.04f),iso(u+.96f,v+.96f),iso(u+.04f,v+.96f)),tone)
    }
    // Recessed central road; seams and conduits remain underneath the model geometry.
    microQuad(listOf(iso(3.2f,.1f,.02f),iso(4.02f,.1f,.02f),iso(4.02f,7.85f,.02f),iso(3.2f,7.85f,.02f)),Color(0xFF364F5C))
    microQuad(listOf(iso(.1f,3.2f,.02f),iso(7.85f,3.2f,.02f),iso(7.85f,4.02f,.02f),iso(.1f,4.02f,.02f)),Color(0xFF364F5C))
    val alive=model.lightsOn
    repeat(14){i->
        val u=.3f+i*.53f
        drawLine(if(alive)microMint.copy(alpha=.65f)else microSteel.copy(alpha=.4f),iso(u,3.48f,.04f),iso(u+.24f,3.48f,.04f),2f)
    }
    val terrainGreen=model.buildings.any{it.id=="greenhouse"&&it.stage==V5BuildingStage.OPERATING}
    if(model.buildings.none{it.id=="greenhouse"&&(it.stage==V5BuildingStage.OPERATING||it.operatingLevel>0)}){
        model.plants.forEach{plant->microPlant(5.5f+plant.plot*.55f,7.4f,plant,phase)}
    }
    listOf(.15f to 1.2f,.2f to 6.65f,7.65f to .8f,6.65f to 7.65f).forEachIndexed{i,(u,v)->microRockAndMoss(u,v,terrainGreen,i)}
    microSites.sortedBy{it.u+it.v+it.w+it.d}.forEach{site->
        val building=model.buildings.firstOrNull{it.id==site.id}?:V5SceneBuilding(site.id,"",V5BuildingStage.RUIN)
        if(model.revealId!=null&&model.revealId!=site.id){drawContext.canvas.saveLayer(Rect(0f,0f,800f,600f),Paint().apply{alpha=.35f});drawMicroBuilding(site,building,model,phase);drawContext.canvas.restore()}
        else drawMicroBuilding(site,building,model,phase)
    }
    // Traffic is on the shared paths; wheels and contact shadows use the building ground plane.
    microRover(3.56f,3.63f,model.vehiclePaint,model.hasTracks,model.hasAntenna)
    model.companions.forEachIndexed{i,companion->
        val t=(phase+i*.28f)%1f
        val u=if(i%2==0)3.58f else 4.36f+sin(t*PI.toFloat()*2)*.45f
        val v=if(i%2==0)4.4f+sin(t*PI.toFloat()*2)*.53f else 3.58f
        microCompanion(u,v,companion,phase,model.companionCosmetic)
    }
    // Small foreground posts ground the scene without obscuring the central walkways.
    listOf(.05f to 3.8f,3.8f to 7.95f,7.95f to 3.8f).forEach{(u,v)->
        microBox(u-.08f,v-.08f,.16f,.16f,.03f,.48f,microDeep)
        val p=iso(u,v,.55f)
        drawCircle(if(alive)microGold else microSteel,3f,p)
        if(alive)drawCircle(microGold.copy(alpha=.09f),13f,p)
    }
    if(!model.companions.isEmpty()&&phase!=0f)repeat(6){i->
        val t=(phase+i*.17f)%1f
        val p=iso(2f+i*.65f,5f-t*1.4f,.2f+t*.7f)
        drawCircle(microMint.copy(alpha=(sin(t*PI).toFloat()*.25f).coerceAtLeast(0f)),1.6f,p)
    }
    if(model.nameplate){
        microBox(2.9f,7.45f,.65f,.3f,.08f,.24f,microDeep)
        microBox(2.94f,7.42f,.57f,.28f,.32f,.06f,microGold)
        val p=iso(3.2f,7.56f,.4f);drawLine(microPale,p-Offset(7f,0f),p+Offset(7f,0f),1.5f)
    }
    model.baseCosmetic?.let{id->
        val p=iso(6.95f,6.5f,.12f);microBox(6.75f,6.3f,.4f,.4f,.05f,.3f,microDeep)
        when(id){
            "base_hologram"->{drawOval(microMint.copy(alpha=.22f),p-Offset(16f,24f),Size(32f,20f));drawCircle(microMint.copy(alpha=.55f),11f,p-Offset(0f,15f),style=Stroke(1.6f))}
            "base_beacon"->{microBox(6.85f,6.4f,.2f,.2f,.35f,.9f,microPale);drawCircle(microMint,4f,iso(6.95f,6.5f,1.32f))}
            else->{drawCircle(microGold.copy(alpha=.12f),18f,p-Offset(0f,13f));drawCircle(microGold,5f,p-Offset(0f,13f))}
        }
    }
    model.revealId?.let{id->
        val site=microSites.firstOrNull{it.id==id}
        val building=model.buildings.firstOrNull{it.id==id}
        drawRect(Color.Black.copy(alpha=.48f),size=Size(800f,600f))
        if(site!=null&&building!=null){
            drawMicroBuilding(site,building.copy(highlighted=true),model.copy(revealId=null),phase)
            model.companions.firstOrNull()?.let{microCompanion(site.u+site.w+.32f,site.v+site.d+.23f,it,phase,model.companionCosmetic)}
        }else if(id=="base_lights"){
            listOf(.05f to 3.8f,3.8f to 7.95f,7.95f to 3.8f).forEach{(u,v)->
                microBox(u-.08f,v-.08f,.16f,.16f,.03f,.48f,microPale)
                val p=iso(u,v,.55f);drawCircle(microGold.copy(alpha=.18f),28f,p);drawCircle(microGold,5f,p)
            }
        }
    }
}
private fun DrawScope.drawMicroBuilding(site:MicroSite,building:V5SceneBuilding,model:V5MicroSceneModel,phase:Float){
    val stage=building.stage
    val operating=stage==V5BuildingStage.OPERATING
    val construction=stage in setOf(V5BuildingStage.FOUNDATION,V5BuildingStage.FRAME,V5BuildingStage.SHELL,V5BuildingStage.POWERING)
    val footprint=listOf(iso(site.u-.11f,site.v-.11f),iso(site.u+site.w+.11f,site.v-.11f),iso(site.u+site.w+.11f,site.v+site.d+.11f),iso(site.u-.11f,site.v+site.d+.11f))
    microQuad(footprint.map{it+Offset(9f,8f)},Color.Black.copy(alpha=.23f))
    microBox(site.u-.09f,site.v-.09f,site.w+.18f,site.d+.18f,0f,.13f,Color(0xFF7C9193))
    if(stage==V5BuildingStage.RUIN){
        microBox(site.u+.18f,site.v+.12f,site.w*.3f,site.d*.78f,.13f,.28f,Color(0xFF607579))
        microBox(site.u+site.w*.67f,site.v+.2f,site.w*.19f,site.d*.52f,.13f,.47f,Color(0xFF607579))
        microBox(site.u+.1f,site.v+site.d*.82f,site.w*.8f,.15f,.13f,.2f,Color(0xFF435C65))
        repeat(3){i->microBox(site.u+.4f+i*.38f,site.v+.8f,.21f,.32f,.13f,.11f,Color(0xFF87938B))}
        return
    }
    if(stage==V5BuildingStage.AVAILABLE){
        val alpha=if(building.highlighted).42f+.10f*sin(phase*2*PI).toFloat()else .18f
        val top=listOf(iso(site.u,site.v,1.0f),iso(site.u+site.w,site.v,1.0f),iso(site.u+site.w,site.v+site.d,1.0f),iso(site.u,site.v+site.d,1.0f))
        microQuad(top,microMint.copy(alpha=.06f))
        microOutline(top,microMint.copy(alpha=alpha),2f)
        val bottom=listOf(iso(site.u,site.v,.16f),iso(site.u+site.w,site.v,.16f),iso(site.u+site.w,site.v+site.d,.16f),iso(site.u,site.v+site.d,.16f))
        top.zip(bottom).forEach{(a,b)->drawLine(microMint.copy(alpha=alpha),a,b,2f)}
        microOutline(bottom,microMint.copy(alpha=alpha),2.2f)
        val p=iso(site.u+site.w*.5f,site.v+site.d*.5f,.75f)
        drawCircle(microDeep,12f,p);drawLine(microMint,p-Offset(5f,0f),p+Offset(5f,0f),2f);drawLine(microMint,p-Offset(0f,5f),p+Offset(0f,5f),2f)
        return
    }
    if(construction&&building.operatingLevel>0){
        when(site.id){
            "workshop"->microWorkshop(site,true,building.operatingLevel,phase)
            "greenhouse"->microGreenhouse(site,true,model.plants,building.operatingLevel,phase)
            "signal"->microSignal(site,true,building.operatingLevel,phase)
            "warp"->microWarp(site,true,phase)
            else->microHabitat(site,true,building.operatingLevel)
        }
    }else if(stage==V5BuildingStage.FOUNDATION){
        microBox(site.u+.05f,site.v+.05f,site.w-.1f,site.d-.1f,.13f,.19f,Color(0xFFACB9B1))
        repeat(4){i->drawLine(microSteel,iso(site.u+.2f+i*.48f,site.v+.1f,.35f),iso(site.u+.2f+i*.48f,site.v+site.d-.1f,.35f),2f)}
    }else if(stage==V5BuildingStage.FRAME){
        microScaffold(site,.95f,microPale)
        microBox(site.u+.15f,site.v+.15f,site.w-.3f,site.d-.3f,.15f,.25f,microSteel)
    }else when(site.id){
        "workshop"->microWorkshop(site,operating||stage==V5BuildingStage.POWERING,building.level,phase)
        "greenhouse"->microGreenhouse(site,operating,model.plants,building.level,phase)
        "warp"->microWarp(site,operating,phase)
        "signal"->microSignal(site,operating,building.level,phase)
        else->microHabitat(site,operating,building.level)
    }
    if(construction){
        microScaffold(site,1.45f,microGold)
        val p=iso(site.u+site.w+.1f,site.v+site.d+.1f,.15f)
        drawRoundRect(microDeep,p-Offset(29f,2f),Size(58f,10f),androidx.compose.ui.geometry.CornerRadius(3f))
        drawRoundRect(microGold,p+Offset(-26f,1f),Size(52f*building.progress.coerceIn(.03f,1f),4f),androidx.compose.ui.geometry.CornerRadius(2f))
    }
    if(building.highlighted||model.revealId==site.id)microOutline(footprint,microMint.copy(alpha=.8f),2.2f)
}
private fun DrawScope.microWorkshop(s:MicroSite,lit:Boolean,level:Int,phase:Float){
    microBox(s.u+.08f,s.v+.08f,s.w-.16f,s.d-.16f,.15f,1.12f,microSteel)
    microBox(s.u+.02f,s.v+.02f,s.w-.04f,s.d-.04f,1.27f,.15f,microPale)
    val a=iso(s.u+.53f,s.v+s.d-.065f,.25f);val b=iso(s.u+s.w-.33f,s.v+s.d-.065f,.25f)
    val c=iso(s.u+s.w-.33f,s.v+s.d-.065f,1.15f);val d=iso(s.u+.53f,s.v+s.d-.065f,1.15f)
    microQuad(listOf(a,b,c,d),microDeep)
    microOutline(listOf(a,b,c,d),if(lit)microGold else microSteel,2.3f)
    microBox(s.u+.2f,s.v+s.d-.2f,.23f,.16f,.35f,.58f,microPale)
    repeat(3){i->drawLine(if(lit)microMint else microSteel,iso(s.u+.23f,s.v+s.d-.025f,.43f+i*.15f),iso(s.u+.38f,s.v+s.d-.025f,.43f+i*.15f),2f)}
    // Roof modules and a moving lift are shaped in the same world coordinates.
    microBox(s.u+.25f,s.v+.25f,.65f,.8f,1.42f,.12f,Color(0xFF385668))
    repeat(3){i->drawLine(microMint.copy(alpha=.6f),iso(s.u+.32f+i*.17f,s.v+.28f,1.55f),iso(s.u+.32f+i*.17f,s.v+.97f,1.55f),1.5f)}
    if(lit)drawLine(microPale,iso(s.u+.7f,s.v+s.d-.02f,.39f+sin(phase*PI*2).toFloat()*.08f),iso(s.u+s.w-.5f,s.v+s.d-.02f,.39f+sin(phase*PI*2).toFloat()*.08f),4f)
    if(level>1)microBox(s.u+s.w-.48f,s.v+.25f,.3f,.9f,1.42f,.2f,microGold)
}
private fun DrawScope.microGreenhouse(s:MicroSite,lit:Boolean,plants:List<V5ScenePlant>,level:Int,phase:Float){
    microBox(s.u+.04f,s.v+.04f,s.w-.08f,s.d-.08f,.15f,.25f,microPale)
    val front=Path().apply{val a=iso(s.u+.06f,s.v+s.d-.06f,.4f);moveTo(a.x,a.y);val b=iso(s.u+.06f,s.v+s.d-.06f,1.3f);val c=iso(s.u+s.w-.06f,s.v+s.d-.06f,1.3f);val d=iso(s.u+s.w-.06f,s.v+s.d-.06f,.4f);cubicTo(b.x,b.y-18f,c.x,c.y-18f,d.x,d.y);close()}
    val roof=Path().apply{
        val a=iso(s.u+.06f,s.v+.06f,.4f);val b=iso(s.u+.06f,s.v+.06f,1.3f);val c=iso(s.u+s.w-.06f,s.v+.06f,1.3f);val d=iso(s.u+s.w-.06f,s.v+.06f,.4f)
        moveTo(a.x,a.y);cubicTo(b.x,b.y-18f,c.x,c.y-18f,d.x,d.y)
        val e=iso(s.u+s.w-.06f,s.v+s.d-.06f,.4f);lineTo(e.x,e.y)
        val f=iso(s.u+s.w-.06f,s.v+s.d-.06f,1.3f);val g=iso(s.u+.06f,s.v+s.d-.06f,1.3f);val h=iso(s.u+.06f,s.v+s.d-.06f,.4f)
        cubicTo(f.x,f.y-18f,g.x,g.y-18f,h.x,h.y);close()
    }
    drawPath(roof,Brush.linearGradient(listOf(Color(0xFF9AD7D5).copy(alpha=.7f),Color(0xFF365D68).copy(alpha=.72f))))
    plants.forEach{plant->microPlant(s.u+.6f+(plant.plot%2)*1.08f,s.v+.65f+(plant.plot/2)*.8f,plant,phase)}
    drawPath(front,Color(0xFFAFDFDC).copy(alpha=.18f));drawPath(front,microPale,style=Stroke(2.5f))
    repeat(4){i->
        val v=s.v+.06f+i*(s.d-.12f)/3
        val a=iso(s.u+.06f,v,.4f);val b=iso(s.u+.06f,v,1.3f);val c=iso(s.u+s.w-.06f,v,1.3f);val d=iso(s.u+s.w-.06f,v,.4f)
        val rib=Path().apply{moveTo(a.x,a.y);cubicTo(b.x,b.y-18f,c.x,c.y-18f,d.x,d.y)}
        drawPath(rib,microPale.copy(alpha=.85f),style=Stroke(2f))
    }
    if(lit)drawLine(microMint,iso(s.u+.12f,s.v+s.d,.43f),iso(s.u+s.w-.12f,s.v+s.d,.43f),3f)
    if(level>1)microBox(s.u+s.w-.35f,s.v+.22f,.25f,.5f,1.25f,.12f,microGold)
}
private fun DrawScope.microWarp(s:MicroSite,lit:Boolean,phase:Float){
    val center=iso(s.u+s.w/2,s.v+s.d/2,.23f)
    drawOval(microDeep,center-Offset(69f,35f),Size(138f,70f))
    drawOval(microSteel,center-Offset(64f,34f),Size(128f,64f),style=Stroke(7f))
    drawOval(if(lit)microMint else microPale.copy(alpha=.4f),center-Offset(50f,26f),Size(100f,50f),style=Stroke(2f))
    listOf(.25f to .4f,1.7f to .4f,.9f to 1.85f).forEach{(u,v)->microBox(s.u+u-.08f,s.v+v-.08f,.16f,.16f,.2f,1.4f,microPale);val p=iso(s.u+u,s.v+v,1.7f);drawCircle(if(lit)microMint else microSteel,3f,p)}
    if(lit){
        val apex=center-Offset(0f,69f+sin(phase*PI*2).toFloat()*4f)
        val light=Path().apply{moveTo(center.x-36f,center.y);lineTo(apex.x,apex.y);lineTo(center.x+36f,center.y);close()}
        drawPath(light,microMint.copy(alpha=.10f));drawCircle(microMint,6f,apex);drawCircle(microMint.copy(alpha=.14f),15f,apex)
    }
}
private fun DrawScope.microSignal(s:MicroSite,lit:Boolean,level:Int,phase:Float){
    microBox(s.u+.12f,s.v+.15f,s.w-.24f,s.d-.3f,.15f,.6f,microSteel)
    microBox(s.u+.1f,s.v+.1f,s.w-.2f,s.d-.2f,.75f,.13f,microPale)
    microBox(s.u+1.03f,s.v+.72f,.14f,.14f,.88f,1.1f,microPale)
    val p=iso(s.u+1.1f,s.v+.78f,2.0f)
    drawOval(Color(0xFF91B6BE),p-Offset(22f,9f),Size(44f,18f));drawOval(microPale,p-Offset(22f,12f),Size(44f,18f),style=Stroke(2.5f))
    drawLine(microSteel,p-Offset(0f,1f),p+Offset(10f,-17f),2f)
    val screen=listOf(iso(s.u+.25f,s.v+s.d-.12f,.35f),iso(s.u+.86f,s.v+s.d-.12f,.35f),iso(s.u+.86f,s.v+s.d-.12f,.67f),iso(s.u+.25f,s.v+s.d-.12f,.67f))
    microQuad(screen,microDeep);if(lit)microOutline(screen,microMint,1.4f)
    if(lit){drawCircle(microGold,3f,p+Offset(10f,-17f));drawArc(microMint.copy(alpha=.3f),205f,110f,false,p-Offset(34f,38f),Size(68f,54f),style=Stroke(1.5f))}
    if(level>1)microBox(s.u+.35f,s.v+.4f,.42f,.43f,.9f,.25f,microGold)
}
private fun DrawScope.microHabitat(s:MicroSite,lit:Boolean,level:Int){
    microBox(s.u+.08f,s.v+.08f,s.w-.16f,s.d-.16f,.15f,.75f,Color(0xFF85A4A8))
    microBox(s.u+.03f,s.v+.03f,s.w-.06f,s.d-.06f,.9f,.2f,microPale)
    val door=listOf(iso(s.u+1.18f,s.v+s.d-.05f,.16f),iso(s.u+1.65f,s.v+s.d-.05f,.16f),iso(s.u+1.65f,s.v+s.d-.05f,.82f),iso(s.u+1.18f,s.v+s.d-.05f,.82f))
    microQuad(door,if(lit)Color(0xFFA4895E)else microDeep)
    val window=listOf(iso(s.u+.25f,s.v+s.d-.05f,.42f),iso(s.u+.9f,s.v+s.d-.05f,.42f),iso(s.u+.9f,s.v+s.d-.05f,.73f),iso(s.u+.25f,s.v+s.d-.05f,.73f))
    microQuad(window,microDeep);if(lit)microOutline(window,microGold,2f)
    microBox(s.u+.92f,s.v+s.d,.9f,.35f,.02f,.13f,microSteel)
    if(level>1)microBox(s.u+.3f,s.v+.35f,.5f,.6f,1.1f,.17f,Color(0xFF739A81))
}
private fun DrawScope.microScaffold(s:MicroSite,height:Float,color:Color){
    val corners=listOf(s.u-.08f to s.v-.08f,s.u+s.w+.08f to s.v-.08f,s.u+s.w+.08f to s.v+s.d+.08f,s.u-.08f to s.v+s.d+.08f)
    corners.forEach{(u,v)->drawLine(color,iso(u,v,.13f),iso(u,v,height),2.5f)}
    microOutline(corners.map{(u,v)->iso(u,v,height)},color.copy(alpha=.8f),2f)
    drawLine(color.copy(alpha=.65f),iso(s.u-.08f,s.v+s.d+.08f,.2f),iso(s.u+s.w+.08f,s.v+s.d+.08f,height),1.5f)
}
private fun DrawScope.microPlant(u:Float,v:Float,plant:V5ScenePlant,phase:Float){
    microBox(u-.23f,v-.2f,.46f,.4f,.43f,.17f,Color(0xFF927E68))
    val p=iso(u,v,.62f);val h=10f+plant.growth.coerceIn(0f,1f)*20f
    val sway=sin(phase*2*PI+plant.plot).toFloat()*1.8f
    drawLine(Color(0xFF5DAB85),p,p+Offset(sway,-h),2.4f)
    repeat(3){i->val q=p+Offset(sway,-h*.45f-i*5);drawOval(Color(0xFF79B999),q-Offset(9f,3f),Size(10f,5f));drawOval(Color(0xFF9FCB9E),q+Offset(0f,-4f),Size(10f,5f))}
    if(plant.species=="glow_moss")drawOval(microMint.copy(alpha=.9f),p-Offset(13f,8f),Size(26f,13f))
    if(plant.growth>=1f){val flower=if(plant.species=="star_flower")Color(0xFFCCB4E7)else microGold;drawCircle(flower,5f,p+Offset(sway,-h));drawCircle(flower.copy(alpha=.13f),10f,p+Offset(sway,-h))}
}
private fun DrawScope.microRover(u:Float,v:Float,paint:Color,tracks:Boolean,antenna:Boolean){
    val p=iso(u,v,.05f);drawOval(Color.Black.copy(alpha=.3f),p-Offset(27f,3f),Size(54f,19f))
    microBox(u-.43f,v-.34f,.86f,.2f,.06f,.22f,microDeep)
    microBox(u-.43f,v+.18f,.86f,.2f,.06f,.22f,microDeep)
    microBox(u-.45f,v-.32f,.9f,.64f,.24f,.33f,paint)
    microBox(u-.19f,v-.25f,.47f,.48f,.57f,.23f,microPale)
    microQuad(listOf(iso(u+.29f,v-.21f,.61f),iso(u+.29f,v+.19f,.61f),iso(u+.29f,v+.19f,.78f),iso(u+.29f,v-.21f,.78f)),Color(0xFF244553))
    val lamp=iso(u+.47f,v-.14f,.46f);drawCircle(microGold,2.3f,lamp)
    if(tracks)repeat(5){i->drawLine(microSteel,iso(u-.34f+i*.16f,v+.39f,.1f),iso(u-.34f+i*.16f,v+.39f,.26f),1.2f)}
    if(antenna){val a=iso(u-.23f,v-.18f,.77f);drawLine(microPale,a,a-Offset(0f,13f),1.6f);drawCircle(microMint,2.3f,a-Offset(0f,13f))}
}
internal fun DrawScope.microCompanion(u:Float,v:Float,companion:V5SceneCompanion,phase:Float,cosmetic:String?=null){
    val p=iso(u,v,.04f);drawOval(Color.Black.copy(alpha=.25f),p-Offset(11f,2f),Size(22f,8f))
    val biological=companion.id=="lanlan"
    val color=if(biological)Color(0xFFADCB95)else if(companion.id=="maintenance")Color(0xFFB0A2CA)else microPale
    val shoulder=iso(u+.17f,v+.18f,.36f)
    // Stage two learns an active greeting. The phase is frozen at zero for low motion/background.
    val greeting=companion.stage>=2&&phase>0f
    val wave=sin(phase*PI.toFloat()*6f)
    val elbow=shoulder+if(greeting)Offset(8f,-5f)else Offset(6f,4f)
    val hand=shoulder+if(greeting)Offset(13f+wave*3f,-17f+cos(phase*PI.toFloat()*6f)*5f)else Offset(10f,7f)
    drawLine(color.lit(.7f),shoulder,elbow,3.1f)
    drawLine(color,elbow,hand,3.1f)
    drawCircle(if(greeting)microGold else color,3.0f,hand)
    microBox(u-.16f,v-.15f,.32f,.3f,.1f,.32f,color)
    microBox(u-.2f,v-.17f,.4f,.34f,.42f,.27f,color)
    val face=iso(u+.205f,v,.56f)
    drawOval(microDeep,face-Offset(7f,5f),Size(14f,9f));drawCircle(microMint,1.4f,face-Offset(3f,1f));drawCircle(microMint,1.4f,face+Offset(2f,0f))
    if(biological){val ear=iso(u,v,.76f);drawOval(color,ear-Offset(8f,9f),Size(6f,13f));drawOval(color,ear+Offset(2f,-7f),Size(6f,13f))}
    else {val head=iso(u,v,.75f);drawLine(microSteel,head,head-Offset(0f,5f),1.5f);drawCircle(microGold,2f,head-Offset(0f,6f))}
    if(companion.stage>=1)drawLine(microGold,iso(u-.16f,v+.17f,.45f),iso(u+.17f,v+.17f,.45f),2.4f)
    if(companion.stage>=2)drawCircle(Color(0xFFC3B1ED),2.5f,iso(u-.13f,v+.16f,.6f))
    if(companion.stage>=3){val q=iso(u,v,.85f);drawCircle(microMint,2.2f,q);drawArc(microMint.copy(alpha=.4f),200f+phase*30,100f,false,q-Offset(9f,6f),Size(18f,11f),style=Stroke(1.1f))}
    when(cosmetic){
        "companion_scarf"->drawLine(Color(0xFFE5AD7D),iso(u-.2f,v+.2f,.42f),iso(u+.2f,v+.2f,.42f),3.2f)
        "companion_goggles"->drawOval(microGold,face-Offset(8f,5f),Size(16f,9f),style=Stroke(1.8f))
        "companion_star"->{val q=iso(u+.21f,v,.34f);drawCircle(Color(0xFFBC9FDE),3f,q);drawLine(microPale,q-Offset(3f,0f),q+Offset(3f,0f),1f)}
    }
    if(companion.selected)drawOval(microMint.copy(alpha=.55f),p-Offset(13f,5f),Size(26f,12f),style=Stroke(1.2f))
}
private fun DrawScope.microRockAndMoss(u:Float,v:Float,living:Boolean,index:Int){
    microBox(u-.17f,v-.13f,.34f,.26f,.05f,.24f,Color(0xFF6E8583))
    if(living){val p=iso(u-.2f,v+.17f,.12f);drawOval(Color(0xFF648D72),p-Offset(16f,5f),Size(32f,13f));drawOval(Color(0xFF7EA383),p-Offset(12f,8f),Size(25f,11f));drawCircle(microMint,2f,p+Offset(index-3f,-4f))}
}
private fun DrawScope.microBox(u:Float,v:Float,w:Float,d:Float,z:Float,h:Float,color:Color){
    val a=iso(u,v,z+h);val b=iso(u+w,v,z+h);val c=iso(u+w,v+d,z+h);val e=iso(u,v+d,z+h)
    microQuad(listOf(e,c,iso(u+w,v+d,z),iso(u,v+d,z)),color.lit(.76f))
    microQuad(listOf(b,c,iso(u+w,v+d,z),iso(u+w,v,z)),color.lit(.57f))
    microQuad(listOf(a,b,c,e),color.lit(1.08f))
    drawLine(color.lit(1.25f).copy(alpha=.55f),a,b,1f);drawLine(color.lit(1.2f).copy(alpha=.4f),a,e,1f)
}
private fun DrawScope.microQuad(points:List<Offset>,color:Color){
    val path=Path().apply{moveTo(points[0].x,points[0].y);points.drop(1).forEach{lineTo(it.x,it.y)};close()}
    drawPath(path,color)
}
private fun DrawScope.microOutline(points:List<Offset>,color:Color,width:Float){
    points.indices.forEach{i->drawLine(color,points[i],points[(i+1)%points.size],width)}
}

/** Art review fixtures only. The running application obtains its model from the saved world. */
internal fun v5SceneMother(index:Int):V5MicroSceneModel{
    val buildingStages=when(index){
        0->listOf(V5BuildingStage.RUIN,V5BuildingStage.RUIN,V5BuildingStage.RUIN,V5BuildingStage.RUIN,V5BuildingStage.RUIN)
        1->listOf(V5BuildingStage.AVAILABLE,V5BuildingStage.AVAILABLE,V5BuildingStage.RUIN,V5BuildingStage.RUIN,V5BuildingStage.OPERATING)
        2->listOf(V5BuildingStage.AVAILABLE,V5BuildingStage.OPERATING,V5BuildingStage.OPERATING,V5BuildingStage.FRAME,V5BuildingStage.OPERATING)
        else->List(5){V5BuildingStage.OPERATING}
    }
    return V5MicroSceneModel(microSites.mapIndexed{i,site->V5SceneBuilding(site.id,when(site.id){"warp"->"跃迁台";"workshop"->"工坊";"greenhouse"->"温室";"signal"->"信号设施";else->"伙伴设施"},buildingStages[i],if(index==3)2 else 1,.45f,index==1&&site.id=="workshop")},
        plants=if(index>=2)listOf(V5ScenePlant("glow_moss",1f,0),V5ScenePlant("star_flower",if(index==3)1f else .45f,1))else emptyList(),
        companions=if(index==0)emptyList()else if(index<3)listOf(V5SceneCompanion("yaya",index-1,true))else listOf(V5SceneCompanion("yaya",3,true),V5SceneCompanion("maintenance",2),V5SceneCompanion("lanlan",1)),
        hasTracks=index>=2,hasAntenna=index>=3,lightsOn=index>0)
}
