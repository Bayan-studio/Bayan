package com.bayan.studio.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.bayan.studio.data.*

@Composable
fun EditorTimeline(vm:BayanViewModel,p:StudioProject,modifier:Modifier=Modifier,onAddLayer:(()->Unit)?=null) {
    var zoom by rememberSaveable(p.id) {mutableFloatStateOf(1f)}
    val begin=if(vm.televisionActive)p.frames.minOfOrNull {it.startMs} ?: 0L else 0L
    val duration=(p.durationMs()-begin).coerceAtLeast(1)
    val accent=MaterialTheme.colorScheme.primary
    Surface(modifier.testTag("frame-timeline"),color=MaterialTheme.colorScheme.surfaceContainerLowest) {
        Column {
            Row(Modifier.fillMaxWidth().heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically) {
                Text("المسار الزمني",Modifier.weight(1f).padding(horizontal=12.dp),style=MaterialTheme.typography.labelMedium)
                IconButton({zoom=(zoom/1.5f).coerceAtLeast(1f)},enabled=zoom>1f){Icon(Icons.Outlined.ZoomOut,"تصغير المسار")}
                IconButton({zoom=(zoom*1.5f).coerceAtMost(12f)},enabled=zoom<12f){Icon(Icons.Outlined.ZoomIn,"تكبير المسار")}
                onAddLayer?.let { add->IconButton(add,modifier=Modifier.testTag("timeline-add-layer")){Icon(Icons.Outlined.Add,"إضافة طبقة وسائط")} }
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val width=maxWidth*zoom
                val pixels=with(LocalDensity.current){width.toPx()}
                val scroll=rememberScrollState()
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Column(Modifier.horizontalScroll(scroll).width(width)) {
                        Canvas(Modifier.fillMaxWidth().height(24.dp)) {
                            repeat((6*zoom).toInt().coerceAtLeast(6)) { i->
                                val x=i*size.width/(6*zoom)
                                drawLine(accent.copy(alpha=.4f),Offset(x,8.dp.toPx()),Offset(x,size.height),1.dp.toPx())
                            }
                        }
                        LazyColumn(Modifier.fillMaxWidth().heightIn(min=96.dp,max=144.dp)) {
                            item { TimelineTrack("الآيات",accent,vm,p,begin,duration,pixels,"timeline-verses") {x->
                                val time=begin+(x/pixels*duration).toLong()
                                val index=p.frames.indexOfLast {time>=it.startMs}.coerceAtLeast(0)
                                vm.selectFrame(index);vm.selectSceneLayer("verse")
                            } }
                            item { TimelineTrack("التلاوة",accent.copy(alpha=.6f),vm,p,begin,duration,pixels,"timeline-audio") {x->vm.stopPlayback();vm.seekTimeline(begin+(x/pixels*duration).toLong())} }
                            items(p.mediaLayers,key={it.id}) {media->
                                TimelineTrack(media.name,if(media.visible)accent.copy(alpha=.8f) else Color.Gray,vm,p,begin,duration,pixels,"timeline-layer-${media.id}",media) {
                                    vm.selectSceneLayer(media.id);vm.stopPlayback();vm.seekTimeline(media.startMs.coerceIn(begin,p.durationMs()))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TimelineTrack(label:String,color:Color,vm:BayanViewModel,p:StudioProject,start:Long,duration:Long,pixels:Float,
    tag:String,media:StudioMedia?=null,onTap:(Float)->Unit) {
    Box(Modifier.fillMaxWidth().height(48.dp).padding(vertical=4.dp).testTag(tag).semantics {contentDescription=label}
        .pointerInput(p.id,tag,duration) {detectTapGestures {onTap(it.x)}}) {
        Canvas(Modifier.fillMaxSize()) {
            val segments=when {
                media!=null->listOf(media.startMs to media.effectiveEnd(p))
                tag=="timeline-audio"->p.sourceAudioPages.map {(it.startMs+p.leadInMs) to (it.startMs+it.durationMs+p.leadInMs)}
                else->p.frames.map {it.startMs to it.endMs}
            }
            segments.forEach { (a,b)->
                val left=((a-start).toFloat()/duration*size.width).coerceIn(0f,size.width)
                val right=((b-start).toFloat()/duration*size.width).coerceIn(0f,size.width)
                if(right>left)drawRoundRect(color.copy(alpha=if(media?.locked==true).35f else .7f),Offset(left,0f),Size((right-left-2.dp.toPx()).coerceAtLeast(1f),size.height))
            }
            val cursor=((vm.timelineMs-start).toFloat()/duration*size.width).coerceIn(0f,size.width)
            drawLine(Color.White,Offset(cursor,0f),Offset(cursor,size.height),2.dp.toPx())
        }
        Text(label,Modifier.align(Alignment.CenterStart).padding(horizontal=8.dp),style=MaterialTheme.typography.labelSmall,
            maxLines=1,color=MaterialTheme.colorScheme.onPrimary)
    }
}

@Composable
fun EditorLayerStack(vm:BayanViewModel,p:StudioProject) {
    Text("الطبقات · أعلى القائمة أمام المشهد",style=MaterialTheme.typography.titleMedium)
    p.resolvedLayerOrder().reversed().forEach {id->
        val media=p.mediaLayers.firstOrNull {it.id==id}
        val selected=vm.selectedLayerId==id
        val visible=if(id=="verse")p.textLayerVisible else media?.visible==true
        val locked=if(id=="verse")p.textLayerLocked else media?.locked==true
        OutlinedCard(onClick={vm.selectSceneLayer(id)},modifier=Modifier.fillMaxWidth().testTag("scene-layer-$id")) {
            Row(Modifier.fillMaxWidth().padding(8.dp),verticalAlignment=Alignment.CenterVertically) {
                Icon(if(id=="verse")Icons.Outlined.TextFields else if(media?.kind=="video")Icons.Outlined.Movie else Icons.Outlined.Image,null)
                Text(if(id=="verse")"نص الآيات والترجمة" else media?.name.orEmpty(),Modifier.weight(1f).padding(horizontal=8.dp),style=MaterialTheme.typography.bodySmall)
                if(selected)Icon(Icons.Outlined.Check,"الطبقة المحددة")
                IconButton({vm.toggleSceneLayer(id)},modifier=Modifier.size(48.dp).testTag("layer-visibility-$id")){Icon(if(visible)Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,if(visible)"إخفاء الطبقة" else "إظهار الطبقة")}
                IconButton({vm.toggleSceneLayerLock(id)},modifier=Modifier.size(48.dp).testTag("layer-lock-$id")){Icon(if(locked)Icons.Outlined.Lock else Icons.Outlined.LockOpen,if(locked)"فك تثبيت الطبقة" else "تثبيت الطبقة")}
            }
            if(selected)Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                TextButton({vm.moveSceneLayer(id,-1)}){Text("للخلف")}
                TextButton({vm.moveSceneLayer(id,1)}){Text("للأمام")}
            }
            media?.takeIf {it.needsRelink}?.let {Text("أعد ربط هذا الملف المحلي من جهازك.",Modifier.padding(12.dp),color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)}
        }
    }
}

@Composable
fun EditorTextLayerControls(vm:BayanViewModel,p:StudioProject) {
    EditorToggle("تثبيت مربع النصوص",p.textLayerLocked,{vm.toggleSceneLayerLock("verse")},"text-layer-locked")
    EditorToggle("إظهار نص الآيات والترجمة",p.textLayerVisible,{vm.toggleSceneLayer("verse")},"text-layer-visible")
    Text(if(p.textLayerLocked)"مربع النصوص مثبت؛ السحب والتكبير باللمس متوقفان. يمكنك متابعة تعديل التنسيق."
        else "ثبّت مربع النصوص بعد ضبط موضعه لتجنب تحريكه بالخطأ.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
}
