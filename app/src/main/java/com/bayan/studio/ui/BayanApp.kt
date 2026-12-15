package com.bayan.studio.ui

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.bayan.studio.BayanApplication
import com.bayan.studio.data.AppLegalDocument
import com.bayan.studio.ui.listening.ListeningMiniPlayer

private enum class BayanTab(val label: String, val icon: ImageVector) {
    STUDIO("الاستوديو", ReferenceIcons.Studio),
    LISTENING("المشغّل", Icons.Outlined.Headphones),
    INDEX("الفهرس", ReferenceIcons.Index),
    MORE("المزيد", ReferenceIcons.More),
}

@Composable
fun BayanApp(
    vm: BayanViewModel = viewModel(),
    openPlayback: Boolean = false,
    onPlaybackOpened: () -> Unit = {},
) {
    val listening = (LocalContext.current.applicationContext as BayanApplication).listening
    var tab by rememberSaveable { mutableStateOf(BayanTab.STUDIO) }
    var listeningMode by rememberSaveable { mutableStateOf(false) }
    var showNowPlaying by rememberSaveable { mutableStateOf(false) }
    var listeningChapterId by rememberSaveable { mutableStateOf<Int?>(null) }
    var choosingIndexReader by rememberSaveable { mutableStateOf(false) }
    val pageState = rememberSaveableStateHolder()
    var selectedSurah by rememberSaveable { mutableIntStateOf(0) }
    var selectedAyah by rememberSaveable { mutableIntStateOf(1) }
    var finalAyah by rememberSaveable { mutableIntStateOf(1) }
    var startupLegal by rememberSaveable { mutableStateOf<AppLegalDocument?>(null) }
    LaunchedEffect(openPlayback, vm.televisionActive, listening.televisionQueueName) {
        if (openPlayback && listening.televisionQueueName != null) onPlaybackOpened()
        else if (openPlayback && !vm.televisionActive) {
            startupLegal = null
            listeningChapterId = null
            choosingIndexReader = false
            showNowPlaying = true
            listeningMode = true
            onPlaybackOpened()
        }
    }
    val view = LocalView.current
    val homeLightStatusBars = MaterialTheme.colorScheme.background.luminance() > .5f
    val scenePreview = remember(vm) {
        movableContentOf<Modifier> { modifier ->
            val project = vm.editor
            val source = vm.repository
            val frame = project?.frames?.getOrNull(vm.previewIndex)
            if (project != null && source != null && frame != null) {
                BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
                    val ratio = if (project.portrait) 9f / 16f else 16f / 9f
                    val fit = if (maxWidth / maxHeight > ratio) Modifier.height(maxHeight).aspectRatio(ratio)
                        else Modifier.width(maxWidth).aspectRatio(ratio)
                    StudioScenePreview(project, frame, source.surahs.first { it.id == project.surahId }.name,
                        vm.timelineMs, vm.previewPlaying, fit, if(vm.televisionFullscreen)null else vm,
                        keepVisualsPlaying = vm.televisionActive && vm.televisionState.pausedByUser)
                }
            }
        }
    }
    SideEffect {
        (view.context as? android.app.Activity)?.let { activity ->
            WindowCompat.getInsetsController(activity.window, view).apply {
                isAppearanceLightStatusBars = !vm.televisionFullscreen && vm.editor == null &&
                    homeLightStatusBars && (listeningMode || vm.televisionSetup ||
                    startupLegal != null || vm.repository == null && tab != BayanTab.MORE)
                isAppearanceLightNavigationBars = false
            }
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, listening) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                listening.downloads.pause()
                vm.onAppStopped()
            }
            if (event == Lifecycle.Event.ON_RESUME) { vm.onAppResumed(); vm.refreshProjects() }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val repo = vm.repository
    TelevisionWindowEffect(vm.televisionActive && vm.televisionFullscreen, vm.televisionPortrait, vm.televisionKeepScreenOn)
    val document = startupLegal
    if (document != null) {
        Box(Modifier.fillMaxSize().safeDrawingPadding()) {
            LegalDocumentScreen(document, onBack = { startupLegal = null }, onMessage = { vm.message = it })
        }
        return
    }
    if (vm.televisionActive && !listeningMode && repo != null) {
        TelevisionPlaybackScreen(vm, scenePreview)
    } else if (listeningMode) {
        ListeningMode(
            studio = vm,
            model = listening,
            openNowPlaying = showNowPlaying,
            onNowPlayingOpened = { showNowPlaying = false },
            indexChapterId = listeningChapterId,
            chooseIndexReader = choosingIndexReader,
            onIndexRequestHandled = { listeningChapterId = null; choosingIndexReader = false },
            onExit = { vm.televisionSetup = false; listeningChapterId = null; choosingIndexReader = false; listeningMode = false },
            televisionPreview = scenePreview,
        )
    } else if (repo != null && vm.editor != null) {
        StudioEditor(vm, repo, scenePreview)
    } else {
        val background = if (repo == null && tab != BayanTab.MORE) Cream else ReferenceHeaderBackground
        Scaffold(containerColor = background, contentColor = Ink, bottomBar = {
            Column(Modifier.fillMaxWidth()) {
                ListeningMiniPlayer(listening, onOpen = { showNowPlaying = true; listeningMode = true })
                NavigationBar(containerColor = Color.Black, tonalElevation = 0.dp) {
                    BayanTab.entries.forEach { destination ->
                        NavigationBarItem(selected = tab == destination, onClick = {
                            vm.stopPlayback()
                            if (destination == BayanTab.LISTENING) listeningMode = true else tab = destination
                        }, icon = { Icon(destination.icon, null, Modifier.size(26.dp)) },
                            label = { Text(destination.label, fontSize = 10.sp,
                                fontWeight = if (tab == destination) FontWeight.Bold else FontWeight.Normal) },
                            colors = NavigationBarItemDefaults.colors(indicatorColor = BayanNavigationSelection.copy(alpha = .18f), selectedIconColor = BayanNavigationSelection, selectedTextColor = BayanNavigationSelection, unselectedTextColor = Color.White, unselectedIconColor = Color.White))
                    }
                }
            }
        }) { padding ->
            Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                pageState.SaveableStateProvider(tab.name) {
                    when {
                        tab == BayanTab.MORE -> MoreScreen(vm, repo)
                        repo == null -> StudioCatalogStatus(vm, onPrivacy = { startupLegal = AppLegalDocument.PRIVACY })
                        tab == BayanTab.STUDIO -> StudioHome(vm, repo,
                            onCreate = {
                                selectedSurah = 1
                                selectedAyah = 1
                                finalAyah = repo.surahs.first { it.id == 1 }.ayahCount
                            },
                            onBrowseIndex = { tab = BayanTab.INDEX })
                        tab == BayanTab.INDEX -> QuranIndexScreen(vm, repo,
                            onSelectSurah = { range ->
                                selectedSurah = range.surah.id
                                selectedAyah = range.startAyah
                                finalAyah = range.endAyah
                            },
                            onListen = { chapterId -> listeningChapterId = chapterId; listeningMode = true },
                            onChooseDefaultReader = { choosingIndexReader = true; listeningMode = true })
                        else -> Unit
                    }
                }
            }
        }
    }
    // Keep the same draft behind progress and error dialogs until the editor actually opens.
    if (selectedSurah > 0 && vm.editor != null) {
        LaunchedEffect(Unit) { selectedSurah = 0 }
    } else if (repo != null && selectedSurah > 0) {
        CreateProjectSheet(vm, repo, onDismiss = { if (!vm.projectOpening) selectedSurah = 0 },
            onCreate = vm::createProject, initialSurahId = selectedSurah,
            initialAyah = selectedAyah, finalAyah = finalAyah)
    }
    if (vm.projectOpening) AlertDialog(onDismissRequest = {}, title = { Text("إعداد المشروع") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("تحميل بيانات السورة المختارة من الحزم المحفوظة أو من Quran.com…")
        }
    }, confirmButton = {})
    vm.projectOpenError?.let { error -> AlertDialog(onDismissRequest = { vm.projectOpenError = null }, title = { Text("تعذّر فتح المشروع") }, text = { Text(error) }, confirmButton = { TextButton(onClick = { vm.projectOpenError = null }) { Text("حسنًا") } }) }
    vm.message?.let { text -> AlertDialog(onDismissRequest = { vm.message = null }, title = { Text("تنبيه") }, text = { Text(text) }, confirmButton = { TextButton(onClick = { vm.message = null }) { Text("حسنًا") } }) }
    vm.exportProgress?.let { progress ->
        AlertDialog(onDismissRequest = {}, title = { Text("جاري تجهيز الفيديو") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("أبقِ التطبيق مفتوحًا حتى يكتمل التصدير.")
                if (progress < 0) LinearProgressIndicator(Modifier.fillMaxWidth()) else LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
                Text(if (progress <= 0) "تجهيز المشاهد والصوت…" else "${arabic(progress)}٪", color = Green)
            }
        }, confirmButton = { TextButton(onClick = vm::cancelExport) { Text("إلغاء التصدير") } })
    }
    vm.exportError?.let { text -> AlertDialog(onDismissRequest = { vm.exportError = null }, title = { Text("لم يكتمل التصدير") }, text = { Text(text) }, confirmButton = { TextButton(onClick = { vm.exportError = null; vm.export() }) { Text("إعادة المحاولة") } }, dismissButton = { TextButton(onClick = { vm.exportError = null }) { Text("إغلاق") } }) }
    vm.exportedUri?.let { uri ->
        val context = LocalContext.current
        AlertDialog(onDismissRequest = { vm.exportedUri = null }, icon = { Icon(Icons.Outlined.CheckCircle, null, tint = Green) }, title = { Text("الفيديو جاهز") }, text = { Text(if (android.os.Build.VERSION.SDK_INT >= 29) "حُفظ فيديو MP4 في مجلد الأفلام على جهازك." else "حُفظ فيديو MP4 في الموقع الذي اخترته.") }, confirmButton = {
            TextButton(onClick = {
                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply { type = "video/mp4"; putExtra(Intent.EXTRA_STREAM, uri); putExtra(Intent.EXTRA_TEXT, "القرآن والتلاوة: Quran.com · Quran Foundation"); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }, "مشاركة الفيديو"))
            }) { Text("مشاركة الفيديو") }
        }, dismissButton = { TextButton(onClick = { vm.exportedUri = null }) { Text("تم") } })
    }
}

@Composable
private fun StudioCatalogStatus(vm: BayanViewModel, onPrivacy: () -> Unit) {
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(32.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text("استوديو الكروما", style = MaterialTheme.typography.headlineLarge)
        Spacer(Modifier.height(24.dp))
        val error = vm.startupError
        if (error == null) {
            CircularProgressIndicator()
            Text("تهيئة فهرس السور…", Modifier.padding(16.dp))
        } else {
            Icon(if (vm.online) Icons.Outlined.CloudOff else Icons.Outlined.WifiOff, null, tint = Green)
            Text(error, Modifier.padding(vertical = 16.dp))
            Text("اتصل بالإنترنت لتهيئة فهرس الاستوديو أول مرة.", style = MaterialTheme.typography.bodySmall, color = Muted)
            Button(onClick = { vm.refreshConnection(); vm.loadQuran() },
                modifier = Modifier.padding(top = 16.dp)) { Text("إعادة المحاولة") }
        }
        TextButton(onClick = onPrivacy) { Text("سياسة الخصوصية") }
    }
}
