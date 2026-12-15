package com.bayan.studio.ui

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.provider.OpenableColumns
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.bayan.studio.data.*
import com.bayan.studio.studio.SceneRenderer
import kotlinx.coroutines.*
import java.util.Locale

private val EditorBackground = BayanDarkColors.background
private val EditorSurface = BayanDarkColors.surface
private val EditorAccent = BayanDarkColors.primary
fun timelineTime(ms: Long): String = String.format(Locale.US, "%02d:%02d.%01d", ms / 60000, ms / 1000 % 60, ms / 100 % 10)

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudioEditor(vm: BayanViewModel, repo: QuranRepository, scenePreview: (@Composable (Modifier) -> Unit)? = null) {
    val p = vm.editor ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val frame = p.frames.getOrNull(vm.previewIndex.coerceIn(0, p.frames.lastIndex.coerceAtLeast(0)))
    val duration = p.durationMs()
    val style = vm.selectedVerseStyle
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val surahName = repo.surahs.first { it.id == p.surahId }.name
    var panel by rememberSaveable { mutableIntStateOf(0) }
    var more by remember { mutableStateOf(false) }
    var fontMenu by remember { mutableStateOf(false) }
    val selectedMedia = vm.selectedLayerId
    var wordsInput by remember(style.maxWordsPerFrame, vm.selectedEffectAyah) { mutableStateOf(style.maxWordsPerFrame.toString()) }
    var frameWords by remember(frame?.id, frame?.wordCount) { mutableStateOf((frame?.wordCount ?: 1).toString()) }
    var resetSplits by remember { mutableStateOf(false) }
    var timelineVisible by rememberSaveable { mutableStateOf(true) }
    var toolsExpanded by rememberSaveable { mutableStateOf(false) }
    var fullScreenPreview by rememberSaveable { mutableStateOf(false) }
    var previewVisible by rememberSaveable { mutableStateOf(true) }
    val portraitFraction = rememberSaveable { mutableFloatStateOf(.56f) }
    val landscapeFraction = rememberSaveable { mutableFloatStateOf(.5f) }
    var previewFraction by if (landscape) landscapeFraction else portraitFraction
    var workspaceSettings by rememberSaveable { mutableStateOf(false) }
    var landscapeLocked by rememberSaveable { mutableStateOf((context as? android.app.Activity)?.requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE) }
    LaunchedEffect(landscape) { if (landscape) toolsExpanded = true }
    fun closeEditor() {
        if (landscapeLocked) (context as? android.app.Activity)?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        vm.closeEditor()
    }
    fun selectSource(uri: android.net.Uri) { runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
    val backgroundPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            selectSource(uri)
            val video = context.contentResolver.getType(uri)?.startsWith("video/") == true
            vm.setBackgroundMedia(uri, video, p.id)
        }
    }
    val mediaPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->vm.addMediaLayers(uris) }
    val mediaRelink = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri->if(uri!=null)vm.addMediaLayers(listOf(uri),vm.selectedLayerId) }
    val saveFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            runCatching { withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(StudioProjectCodec.encode(p)) } ?: error("save") } }
                .onSuccess { vm.message = "حُفظ ملف المشروع. عند نقله إلى جهاز آخر اختر الوسائط المحلية مجددًا." }
                .onFailure { vm.message = "تعذّر حفظ ملف المشروع." }
        }
    }
    val saveVideo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("video/mp4")) { uri ->
        if (uri != null) vm.export(uri)
    }
    val source = if (!p.includeRecitation) null else p.timingAudioUri
    LaunchedEffect(p.id) { if (p.includeRecitation && p.timingAudioUri == null && !vm.televisionActive) vm.loadExactTiming() }
    BackHandler(enabled = vm.exportProgress == null) {
        if (fullScreenPreview) fullScreenPreview = false else closeEditor()
    }
    MaterialTheme(colorScheme = BayanDarkColors.copy(secondary = EditorAccent, onSecondary = BayanDarkColors.onPrimary)) {
        val headerActions: @Composable RowScope.() -> Unit = {

                    IconToggleButton(previewVisible, { previewVisible = it }, modifier = Modifier.size(48.dp).testTag("toggle-studio-preview")) { Icon(if (previewVisible) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff, if (previewVisible) "إخفاء المعاينة" else "إظهار المعاينة") }
                    IconButton(onClick = vm::undo, enabled = vm.canUndo) { Icon(Icons.AutoMirrored.Outlined.Undo, "تراجع") }
                    IconButton(onClick = vm::redo, enabled = vm.canRedo) { Icon(Icons.AutoMirrored.Outlined.Redo, "إعادة التعديل") }
                    Box { IconButton(onClick = { more = true }) { Icon(Icons.Outlined.MoreVert, "خيارات المشروع") }; DropdownMenu(more, { more = false }) {
                        DropdownMenuItem(text = { Text("حجم مساحات العمل والجودة") }, onClick = { more = false; workspaceSettings = true }, modifier = Modifier.testTag("workspace-settings"))
                        DropdownMenuItem(text = { Text(if (landscapeLocked) "اتباع اتجاه الهاتف" else "وضع المونتاج الأفقي") }, leadingIcon = { Icon(Icons.Outlined.ScreenRotation, null) }, onClick = {
                            more = false; landscapeLocked = !landscapeLocked
                            (context as? android.app.Activity)?.requestedOrientation = if (landscapeLocked) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                        })
                        DropdownMenuItem(text = { Text("حفظ ملف المشروع") }, enabled = !vm.televisionActive, onClick = { more = false; saveFile.launch("${p.title}.json") })
                        DropdownMenuItem(text = { Text("تصدير الفيديو") }, leadingIcon = { Icon(Icons.Outlined.FileDownload, null) },
                            enabled = !vm.televisionActive && (!p.includeRecitation || p.sourceAudioComplete) && !p.backgroundNeedsRelink && p.mediaLayers.none { it.needsRelink } && !vm.timingLoading && !vm.fontLoading && !vm.translationsLoading && vm.exportProgress == null,
                            modifier = Modifier.testTag("export-project"), onClick = {
                                more = false
                                if (android.os.Build.VERSION.SDK_INT >= 29) vm.export()
                                else saveVideo.launch("${p.title}.mp4")
                            })
                        if (vm.televisionActive) {
                            DropdownMenuItem(text = { Text("العودة إلى شاشة التلفاز") }, leadingIcon = { Icon(Icons.Outlined.Tv, null) },
                                modifier = Modifier.testTag("return-to-television"), onClick = { more = false; vm.showTelevision() })
                            DropdownMenuItem(text = { Text("إيقاف التلفاز") }, onClick = { more = false; closeEditor() })
                        }

                    } }
        }
        Scaffold(containerColor = EditorBackground, contentColor = MaterialTheme.colorScheme.onBackground, topBar = {
            if (landscape) {
                Row(Modifier.fillMaxWidth().windowInsetsPadding(TopAppBarDefaults.windowInsets).heightIn(min = 48.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = ::closeEditor, enabled = vm.exportProgress == null, modifier = Modifier.size(48.dp)) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "العودة إلى مشاريعي") }
                    Text(p.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
                    headerActions()
                }
            } else {
                TopAppBar(title = { Column { Text(p.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis); Text(if (vm.televisionActive) "جلسة تلفاز · تشغيل متتابع" else if(vm.savingProject)"جارٍ الحفظ محليًا…" else "استوديو الكروما · محفوظ", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } },
                    navigationIcon = { IconButton(onClick = ::closeEditor, enabled = vm.exportProgress == null) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "العودة إلى مشاريعي") } },
                    actions = headerActions, colors = TopAppBarDefaults.topAppBarColors(containerColor = EditorBackground))
            }
        }) { padding ->
            val previewContent: @Composable (Modifier) -> Unit = { modifier ->
                BoxWithConstraints(modifier.background(Color(0xFF070908)).padding(8.dp).testTag("studio-preview-area"), contentAlignment = Alignment.Center) {
                    val ratio = if (p.portrait) 9f / 16f else 16f / 9f
                    val previewModifier = if (maxWidth / maxHeight > ratio) Modifier.height(maxHeight).aspectRatio(ratio) else Modifier.width(maxWidth).aspectRatio(ratio)
                    if (!fullScreenPreview && frame != null) {
                        if (scenePreview != null) scenePreview(previewModifier)
                        else StudioScenePreview(p, frame, surahName, vm.timelineMs, vm.previewPlaying, previewModifier, vm)
                    }
                    if (frame == null) Text("المعاينة جاهزة بعد إعداد الكلمات", color = Color.White, style = MaterialTheme.typography.bodySmall)
                }
            }
            val transportContent: @Composable () -> Unit = {
                EditorPlaybackControls(vm, source, duration, onFullScreen = { fullScreenPreview = true }, onBeforePlay = { if (!landscape) toolsExpanded = false }, compact = landscape)
                if (vm.timingLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
                if(vm.audioPreparing) Text("تجهيز الصفحات ${arabic(vm.audioPreparedPages)} / ${arabic(vm.audioTotalPages)} · المتاح محفوظ على الجهاز",Modifier.padding(horizontal=12.dp),style=MaterialTheme.typography.bodySmall)
                if (vm.playbackBuffering && vm.previewPlaying) Text("تجهيز تشغيل التلاوة…", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
                vm.playbackError?.let { error ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(error, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = vm::playPlayback) { Text("إعادة المحاولة") }
                    }
                }
                vm.timingError?.let { error -> Surface(color = Color(0xFF4A2626)) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(error, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        TextButton(onClick = vm::loadExactTiming) { Text("إعادة المحاولة") }
                    }
                } }
                if (!landscape) Slider(value = vm.timelineMs.toFloat().coerceIn(0f, duration.toFloat()), onValueChange = { vm.stopPlayback(); vm.seekTimeline(it.toLong()) }, valueRange = 0f..duration.toFloat().coerceAtLeast(1f), modifier = Modifier.fillMaxWidth().height(36.dp).padding(horizontal = 16.dp).semantics { contentDescription = "موضع المؤشر في الخط الزمني" })

            }
            val tabsContent: @Composable () -> Unit = {
                ScrollableTabRow(panel, containerColor = EditorSurface, edgePadding = 8.dp, modifier = Modifier.testTag("editor-tool-tabs")) {
                    listOf("التقسيم", "الخلفية", "الوسائط والطبقات", "النص", "المؤثرات", "الترجمة", "الصوت").forEachIndexed { i, label ->
                        Tab(selected = toolsExpanded && panel == i, onClick = { vm.stopPlayback(); toolsExpanded = if (panel == i) !toolsExpanded else true; panel = i }, icon = { Icon(listOf(Icons.Outlined.ContentCut,Icons.Outlined.Wallpaper,Icons.Outlined.Layers,Icons.Outlined.TextFields,Icons.Outlined.AutoAwesome,Icons.Outlined.Translate,Icons.Outlined.GraphicEq)[i],null,Modifier.size(20.dp)) }, text = { Text(label,style=MaterialTheme.typography.labelMedium) })
                    }
                }
            }
            val toolsContent: @Composable (Modifier) -> Unit = { modifier ->
                Column(modifier.background(EditorSurface)) {
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("أدوات ${listOf("التقسيم", "الخلفية", "الوسائط والطبقات", "النص", "المؤثرات", "الترجمة", "الصوت")[panel]}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        IconButton(onClick = { toolsExpanded = false }, modifier = Modifier.size(48.dp).testTag("collapse-editor-tools")) { Icon(Icons.Outlined.KeyboardArrowDown, "طي الأدوات وتكبير المعاينة") }
                    }
                    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 16.dp).testTag("editor-tool-panel"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        when (panel) {
                            0 -> {
                                EditorScopeHeading(vm, "تقسيم الكلمات إلى إطارات")
                                EditorApplyAll("تقسيم الآية", "segmentation", vm)
                                EditorToggle("تفعيل حد الكلمات لكل إطار", style.wordLimitEnabled, { vm.updateSelectedStyle(style.copy(wordLimitEnabled = it)) }, "word-limit-enabled")
                                EditorApplyAll("تفعيل حد الكلمات","wordLimitEnabled",vm)
                                if (style.wordLimitEnabled) {
                                    EditorToggle("السماح بدمج آيات داخل الإطار", style.mergeVerses, { vm.updateSelectedStyle(style.copy(mergeVerses = it)) }, "merge-verses")
                                    EditorApplyAll("دمج الآيات","mergeVerses",vm)
                                    OutlinedTextField(wordsInput, { wordsInput = it }, label = { Text("حد الكلمات الافتراضي لكل إطار") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.fillMaxWidth())
                                    OutlinedButton(onClick = { if (wordsInput.toIntOrNull() in 1..100) resetSplits = true else vm.message = "أدخل عددًا بين ١ و١٠٠." }, modifier = Modifier.fillMaxWidth()) { Text("إعادة تقسيم الآية المحددة") }
                                } else Text("الآية كاملة في إطار واحد. يبقى بإمكانك تخصيص عدد كلمات أي إطار أدناه.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                                if (frame != null) {
                                    Text("الإطار المحدد ${arabic(vm.previewIndex + 1)}", color = EditorAccent, style = MaterialTheme.typography.titleSmall)
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(onClick = { vm.selectFrame((vm.previewIndex - 1).coerceAtLeast(0)) }, enabled = vm.previewIndex > 0, modifier = Modifier.weight(1f)) { Text("الإطار السابق") }
                                        OutlinedButton(onClick = { vm.selectFrame((vm.previewIndex + 1).coerceAtMost(p.frames.lastIndex)) }, enabled = vm.previewIndex < p.frames.lastIndex, modifier = Modifier.weight(1f)) { Text("الإطار التالي") }
                                    }
                                    val font = QuranFonts.resource(style.fontId)
                                    Text(quranGlyphRuns(androidx.compose.ui.text.AnnotatedString(frame.text), font == com.bayan.studio.R.font.uthmanic_hafs),
                                        fontFamily = FontFamily(Font(font)), fontSize = 24.sp, lineHeight = 40.sp)
                                    if (isAyahTimedFrame(frame)) Text("هذه الكلمات تشترك في توقيت منشور واحد؛ لا يمكن اختراع وقت منفصل لكل كلمة.", style = MaterialTheme.typography.bodySmall)
                                    OutlinedTextField(frameWords, { frameWords = it }, enabled = !isAyahTimedFrame(frame), label = { Text("عدد كلمات هذا الإطار فقط") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.fillMaxWidth().testTag("frame-word-count"))
                                    Button(onClick = { val n = frameWords.toIntOrNull(); if (n != null && n in 1..1000) vm.setSelectedWordCount(n) else vm.message = "عدد الكلمات غير صالح." }, enabled = !isAyahTimedFrame(frame), modifier = Modifier.fillMaxWidth()) { Text("تطبيق على الإطار المحدد") }
                                    OutlinedButton(onClick = vm::mergeSelectedFrame, enabled = vm.previewIndex < p.frames.lastIndex, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Outlined.MergeType, null); Text("دمج مع الإطار التالي") }
                                }
                            }
                            1 -> {
                                Text("خلفية الكروما", style = MaterialTheme.typography.titleMedium)
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) { itemsIndexed(listOf(0xFF000000L to "أسود", 0xFF00B140L to "كروما خضراء", 0xFF163D36L to "أخضر عميق", 0xFF172A3FL to "أزرق ليلي")) { _, pair ->
                                    val selected = p.background == pair.first && p.backgroundImageUri == null && p.backgroundVideoUri == null
                                    FilledIconButton(onClick = { vm.updateProject(p.copy(background = pair.first, backgroundImageUri = null, backgroundVideoUri = null, backgroundNeedsRelink=false)) }, modifier = Modifier.size(48.dp).border(1.dp, if (selected) EditorAccent else Color(0xFF8A9A8C), RoundedCornerShape(12.dp)), shape = RoundedCornerShape(12.dp), colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color(pair.first.toInt()))) { Icon(if (selected) Icons.Outlined.Check else Icons.Outlined.Circle, pair.second + if (selected) "، محدد" else "", tint = if (selected) EditorAccent else Color(pair.first.toInt())) }
                                } }
                                OutlinedButton(onClick = { backgroundPicker.launch(arrayOf("image/*", "video/*")) }, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Outlined.PermMedia, null); Spacer(Modifier.width(8.dp)); Text("اختيار صورة أو فيديو للخلفية") }
                                Text(if (p.backgroundVideoUri != null) "خلفية فيديو محلية" else if (p.backgroundImageUri != null) "خلفية صورة محلية" else "الخلفية الافتراضية سوداء", style = MaterialTheme.typography.bodySmall)
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { FilterChip(p.portrait, { vm.updateProject(p.copy(portrait = true)) }, label = { Text("9:16 عمودي") }, modifier = Modifier.heightIn(min = 48.dp)); FilterChip(!p.portrait, { vm.updateProject(p.copy(portrait = false)) }, label = { Text("16:9 أفقي") }, modifier = Modifier.heightIn(min = 48.dp)) }
                                if (p.backgroundImageUri != null || p.backgroundVideoUri != null) EditorBackgroundControls(p) { vm.updateProject(p.copy(backgroundSettings = it)) }
                            }
                            2 -> {
                                EditorToggle("إظهار المسار الزمني",timelineVisible,{timelineVisible=it},"toggle-frame-timeline")
                                if(timelineVisible) EditorTimeline(vm,p,Modifier.fillMaxWidth(),onAddLayer={mediaPicker.launch(arrayOf("image/*","video/*"))})
                                EditorLayerStack(vm,p)
                                Button(onClick = { mediaPicker.launch(arrayOf("image/*", "video/*")) }, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Outlined.Add, null); Text("إضافة وسائط مخصصة") }
                                if (p.mediaLayers.isEmpty()) Text("أضف صورة أو فيديو كطبقة مستقلة، ثم اضبط موضعه ووقت ظهوره.", style = MaterialTheme.typography.bodySmall)
                                p.mediaLayers.forEach { media -> OutlinedCard(onClick = { vm.selectSceneLayer(media.id) }, modifier = Modifier.fillMaxWidth()) { Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) { Icon(if (media.kind == "video") Icons.Outlined.Movie else Icons.Outlined.Image, null); Text(media.name, Modifier.weight(1f).padding(horizontal = 12.dp), maxLines = 2); if (selectedMedia == media.id) Icon(Icons.Outlined.Check, "محدد") } } }
                                p.mediaLayers.firstOrNull {it.id==selectedMedia && it.needsRelink}?.let { OutlinedButton(onClick={mediaRelink.launch(arrayOf("image/*","video/*"))},modifier=Modifier.fillMaxWidth()){Text("إعادة ربط الملف المحلي")} }
                                p.mediaLayers.firstOrNull { it.id == selectedMedia }?.let { media ->
                                    val order = p.resolvedLayerOrder()
                                    val layerIndex = order.indexOf(media.id)
                                    MediaProperties(media, duration,
                                        canMoveBack = layerIndex > 0, canMoveForward = layerIndex < order.lastIndex,
                                        onUpdate = { next -> vm.updateProject(p.copy(mediaLayers = p.mediaLayers.map { if (it.id == media.id) next else it })) },
                                        onDelete = { vm.updateProject(p.copy(mediaLayers = p.mediaLayers.filterNot { it.id == media.id })) },
                                        onMove = { direction -> vm.moveSceneLayer(media.id, direction) })
                                }
                            }
                            3 -> {
                                EditorScopeHeading(vm, "تنسيق النص")
                                EditorTextLayerControls(vm,p)
                                Box { OutlinedButton(onClick = { fontMenu = true }, modifier = Modifier.fillMaxWidth()) { Text(QuranFonts.options.firstOrNull { it.id == style.fontId }?.label ?: style.fontId); Icon(Icons.Outlined.ExpandMore, null) }; DropdownMenu(fontMenu, { fontMenu = false }) { QuranFonts.options.forEach { option -> val reason = QuranFonts.unavailableReason(option.id); DropdownMenuItem(text = { Column { Text(option.label); reason?.let { Text(it, style = MaterialTheme.typography.bodySmall) } } }, enabled = reason == null, onClick = { vm.updateSelectedStyle(style.copy(fontId = option.id)); fontMenu = false }) } } }
                                if (vm.fontLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
                                vm.fontError?.let { error ->
                                    Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                    TextButton(onClick = vm::reloadProjectAnnotations) { Text("إعادة تحميل بيانات الخط") }
                                }
                                EditorApplyAll("الخط", "fontId", vm)
                                EditorToggle("التحريك والتكبير مباشرة في المعاينة",vm.previewEditing,{vm.previewEditing=it},"preview-editing-enabled")
                                EditorValueSlider("حجم النص", style.fontSize, 12f..120f, "sp", { vm.updateSelectedStyle(style.copy(fontSize = it)) }, "verse-font-size")
                                EditorApplyAll("حجم النص", "fontSize", vm)
                                if (style.fontId == "qcf-v4") Text("خط التجويد يحتفظ بألوانه الأصلية؛ لون النص يحدد لوحة فاتحة أو داكنة.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                EditorColorChoice("لون النص", style.textColor) { vm.updateSelectedStyle(style.copy(textColor = it)) }
                                EditorApplyAll("لون النص", "textColor", vm)
                                NumericPosition("موضع النص", style.textX, style.textY, style.textScale, { x,y,scale -> vm.updateSelectedStyle(style.copy(textX = x, textY = y, textScale = scale)) })
                                EditorApplyAll("الموضع والحجم", "position", vm)
                                Row { TextButton(onClick={vm.applySelectedStyleToAll("textX")}){Text("X على الكل")}; TextButton(onClick={vm.applySelectedStyleToAll("textY")}){Text("Y على الكل")}; TextButton(onClick={vm.applySelectedStyleToAll("textScale")}){Text("المقياس على الكل")} }
                                EditorValueSlider("حد الأسطر · صفر بلا حد", style.maxLines.toFloat(), 0f..12f, "سطر", { vm.updateSelectedStyle(style.copy(maxLines = it.toInt())) }, "verse-line-limit")
                                EditorApplyAll("حد الأسطر", "maxLines", vm)
                                EditorToggle("تصغير النص تلقائيًا لملاءمة حد الأسطر", style.autoFitText, { vm.updateSelectedStyle(style.copy(autoFitText = it)) }, "auto-fit-verse-lines")
                                EditorApplyAll("تصغير النص تلقائيًا", "autoFitText", vm)
                                Text("عند إلغاء التصغير، يظهر تنبيه إذا لم يتسع النص؛ لا تُحذف كلمات الآية.", style = MaterialTheme.typography.bodySmall)
                                Text("شكل رقم الآية", style = MaterialTheme.typography.titleSmall)
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    itemsIndexed(listOf("auto" to "تلقائي حسب الخط", "ornament" to "دائرة مزخرفة", "plain" to "رقم فقط", "parentheses" to "قوسان", "none" to "إخفاء")) { _, option ->
                                        FilterChip(style.verseNumberStyle == option.first, { vm.updateSelectedStyle(style.copy(verseNumberStyle = option.first)) }, { Text(option.second) }, modifier = Modifier.heightIn(min = 48.dp))
                                    }
                                }
                                EditorApplyAll("شكل رقم الآية", "verseNumberStyle", vm)
                            }
                            4 -> EditorTextEffects(vm, p)
                            5 -> EditorTranslationControls(vm, p)
                            6 -> {
                                Text("مصدر الصوت والمزامنة", style = MaterialTheme.typography.titleMedium)
                                StudioReciterButton(vm)
                                EditorToggle("فصل الإطارات عند سكتات القارئ", p.splitAtSilence, { vm.updateProject(p.copy(splitAtSilence = it)) }, "split-at-source-silence")
                                Text("يستخدم الفجوات المنشورة ويقيس السكوت في تلاوة القارئ الرسمية؛ لا يقص الصوت ولا يغيّر توقيت الكلمات.", style = MaterialTheme.typography.bodySmall)
                                if (p.splitAtSilence) {
                                    EditorValueSlider("أقل مدة للسكتة", p.silenceGapMs.toFloat(), 100f..3000f, "ms", { vm.updateProject(p.copy(silenceGapMs = it.toLong())) }, "source-silence-threshold")
                                    if (vm.silenceAnalysisLoading) {
                                        LinearProgressIndicator(progress = { vm.silenceAnalysisProgress }, modifier = Modifier.fillMaxWidth())
                                        Text("قياس السكوت من صوت القارئ…", style = MaterialTheme.typography.bodySmall)
                                    }
                                    vm.silenceAnalysisError?.let {
                                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                        TextButton(onClick = vm::retrySilenceAnalysis, enabled = !vm.silenceAnalysisLoading) { Text("إعادة قياس السكوت") }
                                    }
                                    val published = remember(p.frames, p.silenceGapMs) { sourceSilenceGaps(p.frames.flatMap { it.words }, p.silenceGapMs).size }
                                    val measured = p.measuredSilenceGaps.count { it.durationMs >= p.silenceGapMs }
                                    Text(if (p.timingSource !in setOf("quran-api", "quran-mixed-api")) "جهّز توقيت القارئ لرؤية السكتات."
                                        else if (published + measured == 0 && !vm.silenceAnalysisLoading) "لا توجد سكتات قابلة للفصل بهذه المدة؛ جرّب حدًا أقل. توقيت الآية الكامل يبقى غير قابل لتقسيم الكلمات."
                                        else "${arabic(published)} فجوات منشورة · ${arabic(measured)} سكتات مقاسة من الصوت · تُفصل الكلمات على حدود توقيتها الأصلي.",
                                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("source-silence-status"))
                                }
                                EditorValueSlider("صمت قبل البداية", p.leadInMs / 1000f, 0f..10f, "ث", { vm.updateProject(p.copy(leadInMs = (it*1000).toLong())) }, "video-lead-in")
                                EditorValueSlider("صمت بعد النهاية", p.tailOutMs / 1000f, 0f..10f, "ث", { vm.updateProject(p.copy(tailOutMs = (it*1000).toLong())) }, "video-tail-out")

                                if (!vm.televisionActive && p.startAyah == 1 && p.surahId !in setOf(1, 9)) EditorToggle("إضافة البسملة في إطار مستقل", p.includeBasmalah, vm::setIncludeBasmalah, enabled = !vm.timingLoading)
                                Button(onClick = vm::loadExactTiming, enabled = !vm.timingLoading, modifier = Modifier.fillMaxWidth()) {
                                    Text(if (p.studioReciter == null) "تحميل الصوت وتوقيت الكلمات من Quran.com" else "تحميل صوت القارئ وتوقيته")
                                }
                                Text("يُستخدم صوت القارئ المحدد وتوقيته فقط. عندما ينقص توقيت الكلمات، تبقى الآية كاملة على توقيت الآية الرسمي دون تخمين.", style = MaterialTheme.typography.bodySmall)
                                if(p.timingSource == "quran-mixed-api") Text(if (vm.televisionActive) "تظهر الآية كاملة حين يتوفر توقيت الآية أو ملفها الصوتي وحده."
                                    else "يستخدم هذا المشروع المحفوظ توقيت الآية لبعض كلماته. لاستعمال التقسيم الدقيق، اختر إصدارًا بتوقيت كلمات كامل.",
                                    style = MaterialTheme.typography.bodySmall)
                                if (p.usesQuaTiming) Text("توقيت الآيات من Qur’anic Universal Audio (QUD Technologies).",
                                    style = MaterialTheme.typography.bodySmall)
                                if (!vm.televisionActive) EditorToggle("إرفاق الصوت في التصدير", p.includeRecitation, { include ->
                                    vm.stopPlayback(); vm.updateProject(p.copy(includeRecitation = include))
                                    if (include && p.timingAudioUri == null) vm.loadExactTiming()
                                }, enabled = !vm.timingLoading)
                            }
                        }
                        if(panel in setOf(0,3,4,5)) {
                            HorizontalDivider()
                            Button(onClick=vm::applyCurrentVerseChangesToAll,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("apply-current-verse-all")) {
                                Icon(Icons.Outlined.ContentCopy,null);Spacer(Modifier.width(8.dp));Text("تطبيق جميع تغييرات الآية الحالية على كل الآيات")
                            }
                        }
                    }
                }
            }
            BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
                if (landscape && toolsExpanded && previewVisible) {
                    val extent = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
                    Row(Modifier.fillMaxSize().testTag("landscape-editor-workspace")) {
                        Column(Modifier.weight(previewFraction)) {
                            previewContent(Modifier.weight(1f).fillMaxWidth())
                            transportContent()
                        }
                        EditorResizeHandle(horizontal = true, onDelta = { delta ->
                            previewFraction = (previewFraction + delta / extent * if (rtl) -1 else 1).coerceIn(.15f,.85f)
                        }, onSettings = { workspaceSettings = true })
                        Column(Modifier.weight(1f - previewFraction)) {
                            tabsContent()
                            toolsContent(Modifier.weight(1f).fillMaxWidth())
                        }
                    }
                } else {
                    val extent = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
                    Column(Modifier.fillMaxSize()) {
                        if (previewVisible) previewContent(Modifier.fillMaxWidth().weight(if (toolsExpanded) previewFraction else 1f))
                        transportContent()
                        tabsContent()
                        if (toolsExpanded) {
                            if (previewVisible) EditorResizeHandle(horizontal = false, onDelta = { delta ->
                                previewFraction = (previewFraction + delta / extent).coerceIn(.15f,.85f)
                            }, onSettings = { workspaceSettings = true })
                            toolsContent(Modifier.fillMaxWidth().weight(if (previewVisible) 1f - previewFraction else 1f))
                        } else if (!previewVisible) {
                            Column(Modifier.weight(1f).fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(Icons.Outlined.VisibilityOff, null, tint = EditorAccent)
                                Text("المعاينة مخفية", style = MaterialTheme.typography.titleMedium)
                                Text("اختر تبويبًا للتحرير على كامل المساحة، أو أظهر المعاينة من زر العين.", style = MaterialTheme.typography.bodySmall)
                                OutlinedButton(onClick = { previewVisible = true }) { Text("إظهار المعاينة") }
                            }
                        }
                    }
                }
            }
        }
        if (workspaceSettings) AlertDialog(onDismissRequest = { workspaceSettings = false }, title = { Text("مساحة العمل والجودة") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                EditorToggle("إظهار المعاينة", previewVisible, { previewVisible = it }, "workspace-preview-visible")
                EditorValueSlider("حصة المعاينة من المساحة", previewFraction * 100, 15f..85f, "%", { previewFraction = it / 100 }, "workspace-preview-percent")
                Text("يمكنك أيضًا سحب الفاصل بين المعاينة والأدوات.", style = MaterialTheme.typography.bodySmall)
                Text("جودة المعاينة", style = MaterialTheme.typography.titleSmall)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { itemsIndexed(listOf(360,720,1080)) { _, resolution -> FilterChip(p.previewResolution == resolution, { vm.updateProject(p.copy(previewResolution = resolution)) }, { Text("${resolution}p") }, modifier = Modifier.heightIn(min = 48.dp)) } }
                Text("جودة التصدير", style = MaterialTheme.typography.titleSmall)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { itemsIndexed(com.bayan.studio.studio.ExportQuality.resolutions) { _, resolution -> FilterChip(p.exportResolution == resolution, { vm.updateProject(p.copy(exportResolution = resolution)) }, { Text(com.bayan.studio.studio.ExportQuality.resolutionLabel(resolution)) }, modifier = Modifier.heightIn(min = 48.dp)) } }
                Text("الإطارات في الثانية",style=MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) { com.bayan.studio.studio.ExportQuality.frameRates.forEach { fps -> FilterChip(p.exportFrameRate==fps,{vm.updateProject(p.copy(exportFrameRate=fps))},{Text("$fps fps")},modifier=Modifier.heightIn(min=48.dp).testTag("export-fps-$fps")) } }
                val estimate=com.bayan.studio.studio.ExportQuality.estimate(p.durationMs(),p.exportResolution,p.exportFrameRate,p.includeRecitation || (p.backgroundVideoUri!=null && !p.backgroundSettings.videoMuted))
                Text(if(p.sourceAudioComplete)"الحجم التقريبي: ${String.format(Locale.US,"%.1f",estimate.estimatedBytes/1000000.0)} MB" else "تقدير الحجم النهائي بعد اكتمال تجهيز التلاوة.",style=MaterialTheme.typography.bodySmall,modifier=Modifier.testTag("export-size-estimate"))
                Text("الجودة العالية تستهلك وقتًا وذاكرة أكثر. يعتمد دعم التصدير على مرمّز الجهاز.", style = MaterialTheme.typography.bodySmall)
            }
        }, confirmButton = { TextButton(onClick = { workspaceSettings = false }) { Text("تم") } })
        if (fullScreenPreview && frame != null) androidx.compose.ui.window.Dialog(
            onDismissRequest = { fullScreenPreview = false }, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
        ) {
            BackHandler { fullScreenPreview = false }
            Surface(color = Color.Black, modifier = Modifier.fillMaxSize().testTag("fullscreen-studio-preview")) {
                Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("معاينة المشهد", Modifier.weight(1f).padding(16.dp), style = MaterialTheme.typography.titleMedium)
                        IconButton(onClick = { fullScreenPreview = false }, modifier = Modifier.size(48.dp)) { Icon(Icons.Outlined.FullscreenExit, "الخروج من ملء الشاشة") }
                    }
                    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        val ratio = if (p.portrait) 9f / 16f else 16f / 9f
                        val fit = if (maxWidth / maxHeight > ratio) Modifier.height(maxHeight).aspectRatio(ratio) else Modifier.width(maxWidth).aspectRatio(ratio)
                        if (scenePreview != null) scenePreview(fit)
                        else StudioScenePreview(p, frame, surahName, vm.timelineMs, vm.previewPlaying, fit, vm)
                    }
                    EditorPlaybackControls(vm, source, duration, { fullScreenPreview = false }, isFullScreen = true, compact = landscape)
                    if (!landscape) Slider(vm.timelineMs.toFloat().coerceIn(0f, duration.toFloat()), { vm.stopPlayback(); vm.seekTimeline(it.toLong()) }, valueRange = 0f..duration.toFloat().coerceAtLeast(1f), modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).semantics { contentDescription = "موضع المعاينة المكبرة" })
                }
            }
        }
    }
    if (resetSplits) AlertDialog(onDismissRequest = { resetSplits = false }, title = { Text("إعادة تقسيم الآية المحددة؟") }, text = { Text("سيستبدل الحد الجديد تقسيمات هذه الآية. يمكنك تعميمه من زر التطبيق على الكل أو التراجع.") }, confirmButton = { TextButton(onClick = { vm.updateSelectedStyle(style.copy(maxWordsPerFrame = wordsInput.toIntOrNull()?.coerceIn(1,100) ?: 6)); vm.resetSelectedSegmentation(); resetSplits = false }) { Text("إعادة التقسيم") } }, dismissButton = { TextButton(onClick = { resetSplits = false }) { Text("إلغاء") } })
}

@Composable
private fun EditorResizeHandle(horizontal: Boolean, onDelta: (Float) -> Unit, onSettings: () -> Unit) {
    val gesture = Modifier.draggable(rememberDraggableState(onDelta), if (horizontal) Orientation.Horizontal else Orientation.Vertical)
    val size = if (horizontal) Modifier.width(48.dp).fillMaxHeight() else Modifier.height(48.dp).fillMaxWidth()
    Box(size.background(EditorSurface).then(gesture).testTag("resize-editor-workspace"), contentAlignment = Alignment.Center) {
        IconButton(onClick = onSettings, modifier = Modifier.size(48.dp)) {
            Icon(if (horizontal) Icons.Outlined.DragIndicator else Icons.Outlined.DragHandle, "ضبط حجم المعاينة والأدوات")
        }
    }
}

@Composable
@kotlin.OptIn(ExperimentalLayoutApi::class)
private fun EditorPlaybackControls(vm: BayanViewModel, source: String?, duration: Long, onFullScreen: () -> Unit, isFullScreen: Boolean = false, onBeforePlay: () -> Unit = {}, compact: Boolean = false) {
    if (compact) {
        val playControl: @Composable () -> Unit = {
            FilledIconButton(onClick = { if (vm.previewPlaying) vm.stopPlayback() else { onBeforePlay(); if (vm.editor?.includeRecitation == true && source == null) vm.loadExactTiming() else vm.playPlayback() } }, enabled = !vm.timingLoading, modifier = Modifier.size(48.dp)) { Icon(if (vm.previewPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, if (vm.previewPlaying) "إيقاف المعاينة" else "تشغيل المعاينة") }
        }
        val fullscreenControl: @Composable () -> Unit = {
            IconButton(onClick = onFullScreen, modifier = Modifier.size(48.dp).testTag("expand-studio-preview")) { Icon(if (isFullScreen) Icons.Outlined.FullscreenExit else Icons.Outlined.Fullscreen, if (isFullScreen) "الخروج من ملء الشاشة" else "تكبير المعاينة") }
        }
        val seekControl: @Composable (Modifier) -> Unit = { modifier ->
            Box(modifier.height(48.dp)) {
                Text("${timelineTime(vm.timelineMs)} / ${timelineTime(duration)}", style = MaterialTheme.typography.labelSmall.copy(textDirection = TextDirection.Ltr), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.align(Alignment.TopCenter))
                Slider(value = vm.timelineMs.toFloat().coerceIn(0f, duration.toFloat()), onValueChange = { vm.stopPlayback(); vm.seekTimeline(it.toLong()) }, valueRange = 0f..duration.toFloat().coerceAtLeast(1f), modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(28.dp).semantics { contentDescription = "موضع المؤشر في الخط الزمني" })
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
            if (maxWidth < 220.dp) {
                Column(Modifier.fillMaxWidth()) {
                    FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = 2, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        playControl()
                        fullscreenControl()
                    }
                    seekControl(Modifier.fillMaxWidth())
                }
            } else {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    playControl()
                    seekControl(Modifier.weight(1f))
                    fullscreenControl()
                }
            }
        }
        return
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledIconButton(onClick = { if (vm.previewPlaying) vm.stopPlayback() else { onBeforePlay(); if (vm.editor?.includeRecitation == true && source == null) vm.loadExactTiming() else vm.playPlayback() } }, enabled = !vm.timingLoading, modifier = Modifier.size(48.dp)) { Icon(if (vm.previewPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, if (vm.previewPlaying) "إيقاف المعاينة" else "تشغيل المعاينة") }
        Column(Modifier.weight(1f)) {
            Text("${timelineTime(vm.timelineMs)} / ${timelineTime(duration)}", style = MaterialTheme.typography.labelMedium.copy(textDirection = TextDirection.Ltr))
            val timingLabel=when {
                vm.editor?.timingSource !in setOf("quran-api","quran-mixed-api") -> "توقيت تقديري للمعاينة"
                vm.editor?.frames?.getOrNull(vm.previewIndex)?.let(::isAyahTimedFrame)==true -> "توقيت مجموعة كلمات من المصدر"
                else -> "توقيت الكلمات من المصدر"
            }
            Text(if (vm.timingLoading) "جاري تحميل التلاوة وتوقيت الكلمات…" else "إطار ${arabic(vm.previewIndex + 1)} · $timingLabel", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onClick = onFullScreen, modifier = Modifier.size(48.dp).testTag("expand-studio-preview")) { Icon(if (isFullScreen) Icons.Outlined.FullscreenExit else Icons.Outlined.Fullscreen, if (isFullScreen) "الخروج من ملء الشاشة" else "تكبير المعاينة") }
    }
}

@Composable
private fun NumericPosition(title: String, x: Float, y: Float, scale: Float, onChange: (Float,Float,Float)->Unit) {
    var sx by remember(x) { mutableStateOf((x * 100).toInt().toString()) }; var sy by remember(y) { mutableStateOf((y * 100).toInt().toString()) }; var ss by remember(scale) { mutableStateOf((scale * 100).toInt().toString()) }
    Text(title, style = MaterialTheme.typography.titleSmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf(Triple("X %",sx,{ v:String -> sx=v }),Triple("Y %",sy,{v:String->sy=v}),Triple("الحجم %",ss,{v:String->ss=v})).forEach { (label,value,change) -> OutlinedTextField(value,change,label={Text(label)},modifier=Modifier.weight(1f),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),singleLine=true) } }
    OutlinedButton(onClick = { onChange(((sx.toFloatOrNull() ?:0f)/100).coerceIn(-1f,1f), ((sy.toFloatOrNull()?:0f)/100).coerceIn(-1f,1f),((ss.toFloatOrNull()?:100f)/100).coerceIn(.1f,4f)) }, modifier=Modifier.fillMaxWidth()) { Text("تطبيق الموضع والحجم") }
}

@Composable
private fun MediaProperties(media: StudioMedia, duration: Long, canMoveBack: Boolean, canMoveForward: Boolean, onUpdate:(StudioMedia)->Unit,onDelete:()->Unit,onMove:(Int)->Unit) {
    var start by remember(media.id,media.startMs) { mutableStateOf((media.startMs/1000f).toString()) }; var end by remember(media.id,media.endMs) { mutableStateOf((media.endMs/1000f).toString()) }
    var opacity by remember(media.id, media.opacity) { mutableFloatStateOf(media.opacity) }
    if(!media.locked)NumericPosition("موضع الوسيط",media.x,media.y,media.scale,{x,y,s->onUpdate(media.copy(x=x,y=y,scale=s))})
    else Text("موضع الطبقة مقفل؛ فك قفل الحركة لتغييره.",style=MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) { OutlinedTextField(start,{start=it},label={Text("الدخول (ث)")},modifier=Modifier.weight(1f),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal)); OutlinedTextField(end,{end=it},label={Text("الخروج (ث)")},modifier=Modifier.weight(1f),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal)) }
    OutlinedButton(onClick={val a=((start.toFloatOrNull()?:0f)*1000).toLong().coerceIn(0,duration-1); val b=((end.toFloatOrNull()?:duration/1000f)*1000).toLong().coerceIn(a+1,duration);onUpdate(media.copy(startMs=a,endMs=b))},modifier=Modifier.fillMaxWidth()){Text("تطبيق توقيت الوسيط")}
    if(media.kind=="image")EditorToggle("الظهور حتى نهاية المشروع",media.endAtProjectEnd,{onUpdate(media.copy(endAtProjectEnd=it))},"layer-end-with-project")
    Text("الشفافية ${arabic((opacity*100).toInt())}٪")
    Slider(opacity,{opacity=it},onValueChangeFinished={onUpdate(media.copy(opacity=opacity))},modifier=Modifier.semantics{contentDescription="شفافية الوسيط"})
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick={onMove(-1)},enabled=canMoveBack,modifier=Modifier.weight(1f).heightIn(min=48.dp).testTag("media-property-move-back")){Text("للخلف")}
        OutlinedButton(onClick={onMove(1)},enabled=canMoveForward,modifier=Modifier.weight(1f).heightIn(min=48.dp).testTag("media-property-move-forward")){Text("للأمام")}
        TextButton(onClick=onDelete,modifier=Modifier.heightIn(min=48.dp)){Text("حذف")}
    }
}

