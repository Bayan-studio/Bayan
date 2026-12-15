package com.bayan.studio.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ExitToApp
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bayan.studio.data.ListeningExitBehavior
import com.bayan.studio.data.QuranRepository
import com.bayan.studio.ui.listening.ListeningAddDialog
import com.bayan.studio.ui.listening.ListeningAddReaderToPlaylistDialog
import com.bayan.studio.ui.listening.ListeningCatalogCheck
import com.bayan.studio.ui.listening.ListeningChapter
import com.bayan.studio.ui.listening.ListeningDeleteDialog
import com.bayan.studio.ui.listening.ListeningDiscovery
import com.bayan.studio.ui.listening.ListeningDownloadsScreen
import com.bayan.studio.ui.listening.ListeningLibrary
import com.bayan.studio.ui.listening.ListeningLoad
import com.bayan.studio.ui.listening.ListeningMiniPlayer
import com.bayan.studio.ui.listening.ListeningNameDialog
import com.bayan.studio.ui.listening.ListeningNowPlaying
import com.bayan.studio.ui.listening.ListeningPlaylist
import com.bayan.studio.ui.listening.ListeningPlaylistAddition
import com.bayan.studio.ui.listening.ListeningPlaylistDetail
import com.bayan.studio.ui.listening.ListeningReader
import com.bayan.studio.ui.listening.ListeningReaderDetail
import com.bayan.studio.ui.listening.ListeningReaderDialog
import com.bayan.studio.ui.listening.ListeningReaderAddition
import com.bayan.studio.ui.listening.ListeningStatus
import com.bayan.studio.ui.listening.ListeningTrack
import com.bayan.studio.ui.listening.ListeningViewModel
import com.bayan.studio.ui.listening.listeningPlayerBackground

private enum class ListeningTab { HOME, PLAYLISTS, TELEVISION }

@Composable
internal fun ListeningMode(
    studio: BayanViewModel,
    model: ListeningViewModel,
    openNowPlaying: Boolean,
    onNowPlayingOpened: () -> Unit,
    indexChapterId: Int?,
    chooseIndexReader: Boolean,
    onIndexRequestHandled: () -> Unit,
    onExit: () -> Unit,
    televisionPreview: @Composable (Modifier) -> Unit,
) {
    val focus = LocalFocusManager.current
    val snackbar = remember { SnackbarHostState() }
    val homeState = rememberSaveableStateHolder()
    val homeListState = rememberLazyListState()
    var tab by rememberSaveable { mutableStateOf(ListeningTab.HOME) }
    var confirmExit by rememberSaveable { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf("") }
    var readerKey by rememberSaveable { mutableStateOf<String?>(null) }
    var playlistId by rememberSaveable { mutableStateOf<String?>(null) }
    var showDownloads by rememberSaveable { mutableStateOf(false) }
    var nowPlaying by rememberSaveable { mutableStateOf(false) }
    val restoreOnEntry = rememberSaveable { indexChapterId == null && !chooseIndexReader }
    var pickerChapterId by rememberSaveable { mutableStateOf<String?>(null) }
    var choosingForIndex by rememberSaveable { mutableStateOf(false) }
    var rememberIndexReader by rememberSaveable { mutableStateOf(false) }
    var indexNotice by rememberSaveable { mutableStateOf<String?>(null) }
    var playlistAddition by remember { mutableStateOf<ListeningPlaylistAddition?>(null) }
    var addPlayerEdition by remember { mutableStateOf<ListeningTrack?>(null) }
    var choosingPlaylistReader by rememberSaveable { mutableStateOf(false) }
    var playlistReader by remember { mutableStateOf<ListeningReader?>(null) }
    var createPlaylist by remember { mutableStateOf(false) }
    var renamePlaylist by remember { mutableStateOf<ListeningPlaylist?>(null) }
    var deletePlaylist by remember { mutableStateOf<ListeningPlaylist?>(null) }

    DisposableEffect(model) {
        model.enter()
        onDispose { model.cancelDiscoverySetup() }
    }
    val notice = model.playlistNotice
    LaunchedEffect(notice) {
        notice?.let { snackbar.showSnackbar(it); model.clearPlaylistNotice() }
    }
    val repo = studio.repository
    val televisionActive = studio.televisionActive && repo != null
    LaunchedEffect(openNowPlaying, televisionActive, model.loadingResume, model.openRestoredPlayer, indexChapterId, chooseIndexReader) {
        val reopen = model.openRestoredPlayer && restoreOnEntry && indexChapterId == null && !chooseIndexReader
        if (model.openRestoredPlayer && !restoreOnEntry) model.restoredPlayerOpened()
        if ((openNowPlaying || reopen) && !televisionActive && !model.loadingResume) {
            tab = ListeningTab.HOME
            studio.televisionSetup = false
            confirmExit = false
            nowPlaying = model.hasPlayback
            model.restoredPlayerOpened()
            if (openNowPlaying) onNowPlayingOpened()
        }
    }
    LaunchedEffect(tab, repo, televisionActive) {
        if (tab == ListeningTab.TELEVISION && repo != null && !televisionActive) studio.showTelevisionSetup()
    }
    fun navigate(destination: ListeningTab) {
        focus.clearFocus()
        if (indexChapterId != null || chooseIndexReader) onIndexRequestHandled()
        if (destination != ListeningTab.TELEVISION) studio.televisionSetup = false
        if (destination != ListeningTab.HOME && model.discoveryStart == ListeningLoad.Loading) model.cancelDiscoverySetup()
        if (destination == ListeningTab.TELEVISION && tab != destination) {
            model.pausePlayback()
        }
        if (!nowPlaying && tab == destination && destination == ListeningTab.HOME) readerKey = null
        if (!nowPlaying && tab == destination && destination == ListeningTab.PLAYLISTS) {
            playlistId = null
            showDownloads = false
        }
        tab = destination
        nowPlaying = false
    }
    BackHandler(enabled = !televisionActive) {
        when {
            nowPlaying -> nowPlaying = false
            tab == ListeningTab.PLAYLISTS && playlistId != null -> playlistId = null
            tab == ListeningTab.PLAYLISTS && showDownloads -> showDownloads = false
            tab != ListeningTab.HOME -> navigate(ListeningTab.HOME)
            readerKey != null -> readerKey = null
            else -> confirmExit = true
        }
    }
    val catalog = (model.catalog as? ListeningLoad.Ready)?.value
    val savedReaderKey = studio.indexListeningReaderKey
    val savedSourceId = savedReaderKey?.substringBefore(':')
    LaunchedEffect(indexChapterId, chooseIndexReader, savedSourceId) {
        if (indexChapterId != null || chooseIndexReader) {
            if (chooseIndexReader || savedSourceId == null) model.loadFullCatalog()
            else {
                model.loadCatalog()
                model.loadCatalogSource(savedSourceId)
            }
        }
    }
    LaunchedEffect(pickerChapterId, choosingPlaylistReader) {
        if (pickerChapterId != null || choosingPlaylistReader) model.loadFullCatalog()
    }
    val savedReaderParent = savedReaderKey?.let { key ->
        catalog?.readers?.firstOrNull { it.key != key && it.ownsEditionKey(key) }
    }
    val savedEditions = savedReaderParent?.let { model.readerEditions[it.key] }
    val savedReader = catalog?.readers?.firstOrNull { it.key == savedReaderKey }
        ?: (savedEditions as? ListeningLoad.Ready)?.value?.firstOrNull { it.key == savedReaderKey }
    val requestedChapter = indexChapterId?.let { id ->
        catalog?.chapters?.firstOrNull { it.id == id.toString() }
            ?: repo?.surahs?.firstOrNull { it.id == id }?.let {
                ListeningChapter(it.id.toString(), it.name, it.englishName, it.ayahCount)
            }
    }
    val savedReaderAvailability = savedReaderKey?.let { model.readerChapters[it] }
    val waitingForDefaultSource = savedReader == null &&
        savedReaderParent == null && savedSourceId != null && savedSourceId in model.catalogSourceIds &&
        (model.catalogChecks[savedSourceId] == null || model.catalogChecks[savedSourceId] == ListeningCatalogCheck.LOADING)
    LaunchedEffect(requestedChapter, catalog, savedReader, savedReaderAvailability, savedEditions, waitingForDefaultSource, confirmExit) {
        if (requestedChapter == null || catalog == null || confirmExit || waitingForDefaultSource) return@LaunchedEffect
        if (savedReader == null && savedReaderParent != null) {
            when (savedEditions) {
                ListeningLoad.Idle, null -> {
                    model.loadEditions(savedReaderParent)
                    return@LaunchedEffect
                }
                ListeningLoad.Loading -> return@LaunchedEffect
                is ListeningLoad.Ready, is ListeningLoad.Error -> Unit
            }
        }
        val hasRecording = savedReader?.let { reader ->
            reader.chapterIds?.contains(requestedChapter.id) ?: when (savedReaderAvailability) {
                ListeningLoad.Idle, null -> {
                    model.loadReader(reader)
                    return@LaunchedEffect
                }
                ListeningLoad.Loading -> return@LaunchedEffect
                is ListeningLoad.Ready -> requestedChapter.id in savedReaderAvailability.value
                is ListeningLoad.Error -> false
            }
        } ?: false
        if (savedReader != null && hasRecording) {
            model.play(listOf(savedReader.track(requestedChapter)))
            nowPlaying = true
        } else {
            choosingForIndex = true
            pickerChapterId = requestedChapter.id
            if (savedReaderKey != null) indexNotice = "تعذّرت إتاحة هذه السورة بالقارئ الافتراضي. اختر تسجيلًا آخر."
        }
        onIndexRequestHandled()
    }
    val pickedChapter = pickerChapterId?.let { id ->
        catalog?.chapters?.firstOrNull { it.id == id } ?: repo?.surahs?.firstOrNull { it.id.toString() == id }?.let {
            ListeningChapter(id, it.name, it.englishName, it.ayahCount)
        }
    }
    val reader = catalog?.readers?.firstOrNull { it.key == readerKey }
    val playlists = (model.playlists as? ListeningLoad.Ready)?.value.orEmpty()
    val playlist = playlists.firstOrNull { it.id == playlistId }
    LaunchedEffect(choosingPlaylistReader) { if (choosingPlaylistReader) model.loadFullCatalog() }
    LaunchedEffect(readerKey, reader) { reader?.let(model::loadReader) }
    LaunchedEffect(playlistAddition, createPlaylist, renamePlaylist, deletePlaylist, playlistReader) { model.clearPlaylistWriteError() }
    val showsPlayer = nowPlaying && model.hasPlayback
    LaunchedEffect(model.hasPlayback) { if (!model.hasPlayback) nowPlaying = false }

    if (confirmExit) {
        val stopOnExit = studio.listeningExitBehavior == ListeningExitBehavior.STOP
        AlertDialog(
            onDismissRequest = { confirmExit = false },
            title = { Text("الخروج من المشغّل؟") },
            text = {
                Text(when {
                    televisionActive || stopOnExit && model.hasPlayback -> "سيُغلق المشغّل وتتوقّف التلاوة."
                    model.playback.showsPause -> "ستعود إلى الشاشة السابقة وتستمر التلاوة في الخلفية."
                    else -> "ستعود إلى الشاشة السابقة."
                })
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (televisionActive) studio.stopTelevision()
                        if (stopOnExit) model.stopPlayback()
                        onExit()
                    },
                    modifier = Modifier.testTag("listening-confirm-exit"),
                ) { Text("خروج") }
            },
            dismissButton = {
                TextButton(onClick = { confirmExit = false }, modifier = Modifier.testTag("listening-cancel-exit")) { Text("البقاء") }
            },
        )
    }
    if (televisionActive) {
        TelevisionPlaybackScreen(studio, televisionPreview)
        return
    }
    val waitingForIndex = indexChapterId != null || chooseIndexReader && catalog == null
    val indexCatalogError = (model.catalog as? ListeningLoad.Error)?.message ?: studio.startupError.takeIf {
        indexChapterId != null && requestedChapter == null && model.catalogPendingSourceIds.isEmpty()
    }
    Scaffold(
        modifier = Modifier.fillMaxSize().imePadding().testTag("listening-mode"),
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        containerColor = if (showsPlayer && !waitingForIndex) listeningPlayerBackground else MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            Column(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
                if (!showsPlayer && tab != ListeningTab.TELEVISION) ListeningMiniPlayer(model = model, onOpen = { nowPlaying = true })
                val navItems = listOf(
                    ListeningDestination("الرئيسية", Icons.Outlined.Home, tab == ListeningTab.HOME, "listening-home") {
                        navigate(ListeningTab.HOME)
                    },
                    ListeningDestination("القوائم", Icons.Outlined.LibraryMusic, tab == ListeningTab.PLAYLISTS, "listening-library") {
                        navigate(ListeningTab.PLAYLISTS)
                    },
                    ListeningDestination("تلفاز القرآن", Icons.Outlined.Tv, tab == ListeningTab.TELEVISION, "open-television") {
                        navigate(ListeningTab.TELEVISION)
                    },
                    ListeningDestination("خروج", Icons.AutoMirrored.Outlined.ExitToApp, false, "listening-exit") {
                        focus.clearFocus()
                        confirmExit = true
                    },
                )
                val configuration = LocalConfiguration.current
                if (configuration.screenHeightDp < 500 && configuration.screenWidthDp > configuration.screenHeightDp) {
                    Row(Modifier.fillMaxWidth().background(Color.Black)
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                        .selectableGroup().testTag("listening-navigation"), verticalAlignment = Alignment.CenterVertically) {
                        navItems.forEach { destination ->
                            val color = if (destination.selected) BayanNavigationSelection else Color.White
                            Row(Modifier.weight(1f).heightIn(min = 48.dp)
                                .selectable(destination.selected, role = Role.Tab, onClick = destination.action).testTag(destination.tag)
                                .padding(horizontal = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                verticalAlignment = Alignment.CenterVertically) {
                                Icon(destination.icon, null, tint = color)
                                Text(destination.label, style = MaterialTheme.typography.labelMedium, color = color,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                } else NavigationBar(containerColor = Color.Black, tonalElevation = 0.dp, modifier = Modifier.testTag("listening-navigation")) {
                    navItems.forEach { destination ->
                        NavigationBarItem(
                            selected = destination.selected, onClick = destination.action,
                            modifier = Modifier.testTag(destination.tag),
                            icon = { Icon(destination.icon, contentDescription = null) },
                            label = { Text(destination.label, style = MaterialTheme.typography.labelMedium) },
                            colors = NavigationBarItemDefaults.colors(
                                indicatorColor = Color.Transparent,
                                selectedIconColor = BayanNavigationSelection, selectedTextColor = BayanNavigationSelection,
                                unselectedIconColor = Color.White, unselectedTextColor = Color.White,
                            ),
                        )
                    }
                }
            }
        },
    ) { insets ->
        Box(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets), contentAlignment = Alignment.TopCenter) {
            when {
                tab == ListeningTab.TELEVISION -> ListeningTelevision(studio, repo, onBack = { navigate(ListeningTab.HOME) })
                waitingForIndex -> IndexListeningStatus(
                    requestedChapter?.title, catalogError = indexCatalogError,
                    onRetry = {
                        model.loadCatalog()
                        savedSourceId?.let(model::retryCatalogSource)
                        if (chooseIndexReader || savedSourceId == null) model.retryUnavailableSources()
                        if (requestedChapter == null && indexChapterId != null && repo == null) studio.loadQuran()
                    },
                    onBack = onIndexRequestHandled,
                    onClear = if (chooseIndexReader && savedReaderKey != null) {
                        { studio.setIndexListeningReaderKey(null) }
                    } else null,
                )
                showsPlayer -> ListeningNowPlaying(
                    model, settings = studio,
                    onBack = { nowPlaying = false }, onAdd = { playlistAddition = ListeningPlaylistAddition(listOf(it)) },
                    onAddReader = { addPlayerEdition = it },
                )
                tab == ListeningTab.PLAYLISTS && playlist != null -> ListeningPlaylistDetail(
                    playlist, model, onBack = { playlistId = null },
                    onBrowse = { navigate(ListeningTab.HOME); readerKey = null },
                    onRename = { renamePlaylist = playlist }, onDelete = { deletePlaylist = playlist },
                    onAddReader = { choosingPlaylistReader = true },
                    onPlayTelevision = { studio.startTelevisionPlaylist(playlist.name, playlist.tracks) },
                )
                tab == ListeningTab.PLAYLISTS && showDownloads -> ListeningDownloadsScreen(
                    model, studio = studio, onBack = { showDownloads = false }, onOpen = { playlistId = it },
                )
                tab == ListeningTab.PLAYLISTS -> ListeningLibrary(model, onOpen = { playlistId = it },
                    onCreate = { createPlaylist = true }, onDownloads = { showDownloads = true })
                reader != null -> ListeningReaderDetail(
                    reader, catalog.chapters, model,
                    onBack = { readerKey = null }, onAdd = { playlistAddition = ListeningPlaylistAddition(listOf(it)) },
                    onSaveReader = { tracks, name -> playlistAddition = ListeningPlaylistAddition(tracks, name) },
                )
                else -> homeState.SaveableStateProvider("discovery") {
                    ListeningDiscovery(
                        model, search, onSearch = { search = it },
                        onReader = { model.cancelDiscoverySetup(); focus.clearFocus(); readerKey = it.key },
                        onChapter = { focus.clearFocus(); pickerChapterId = it.id },
                        onRandomStarted = { focus.clearFocus(); nowPlaying = true },
                        listState = homeListState,
                    )
                }
            }
        }
    }

    fun closeReaderDialog() {
        if (chooseIndexReader) onIndexRequestHandled()
        pickerChapterId = null
        choosingForIndex = false
        rememberIndexReader = false
        indexNotice = null
    }
    if (!confirmExit && catalog != null && (pickedChapter != null || chooseIndexReader)) {
        ListeningReaderDialog(
            pickedChapter, catalog.readers,
            model = model,
            onDismiss = ::closeReaderDialog,
            onSelect = { chosen ->
                if (chooseIndexReader || rememberIndexReader) studio.setIndexListeningReaderKey(chosen.key)
                if (pickedChapter != null) {
                    model.play(listOf(chosen.track(pickedChapter)))
                    nowPlaying = true
                }
                closeReaderDialog()
            },
            footer = if (chooseIndexReader || choosingForIndex) {
                {
                    if (chooseIndexReader && savedReaderKey != null) {
                        Text(savedReader?.let { "${it.name} · ${it.detail ?: it.sourceName}" } ?: "يوجد اختيار افتراضي محفوظ",
                            style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { studio.setIndexListeningReaderKey(null) }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text("إزالة القارئ الافتراضي")
                        }
                    }
                    if (choosingForIndex) {
                        indexNotice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .testTag("listening-save-index-default")
                            .toggleable(rememberIndexReader, role = Role.Checkbox, onValueChange = { rememberIndexReader = it }),
                            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(rememberIndexReader, onCheckedChange = null)
                            Text("حفظ الاختيار قارئًا افتراضيًا للفهرس", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            } else null,
        )
    }
    if (choosingPlaylistReader && playlist != null) {
        val selectedReader = playlistReader
        val close = { choosingPlaylistReader = false; playlistReader = null }
        when {
            selectedReader != null -> ListeningAddReaderToPlaylistDialog(
                playlist, selectedReader, model, onChooseAnother = { playlistReader = null }, onDismiss = close,
            )
            catalog != null -> ListeningReaderDialog(
                chapter = null, readers = catalog.readers, model = model,
                onDismiss = close, onSelect = { playlistReader = it }, title = "إضافة تلاوات قارئ",
                footer = {
                    when {
                        model.catalogPendingSourceIds.isNotEmpty() -> Text("جارٍ تحميل بقية المصادر…",
                            style = MaterialTheme.typography.bodySmall)
                        model.catalogUnavailableSourceIds.isNotEmpty() -> TextButton(
                            onClick = model::retryUnavailableSources, modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("إعادة تحميل المصادر غير المتاحة") }
                    }
                },
            )
            else -> AlertDialog(
                onDismissRequest = close, title = { Text("إضافة تلاوات قارئ") },
                text = {
                    val failure = model.catalog as? ListeningLoad.Error
                    if (failure != null) ListeningStatus(failure.message, model::retryUnavailableSources)
                    else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("جارٍ تحميل القرّاء…")
                    }
                },
                confirmButton = { TextButton(onClick = close, modifier = Modifier.heightIn(min = 48.dp)) { Text("إغلاق") } },
            )
        }
    }
    addPlayerEdition?.let { track ->
        ListeningReaderAddition(track, model, onDismiss = { addPlayerEdition = null }) { addition ->
            addPlayerEdition = null
            playlistAddition = addition
        }
    }
    if (!createPlaylist) playlistAddition?.let { addition ->
        ListeningAddDialog(addition, model, onDismiss = { playlistAddition = null }, onCreate = { createPlaylist = true })
    }
    if (createPlaylist || renamePlaylist != null) {
        ListeningNameDialog(renamePlaylist, playlistAddition, model,
            onDismiss = { createPlaylist = false; renamePlaylist = null },
            onSaved = { id ->
                createPlaylist = false
                renamePlaylist = null
                playlistAddition = null
                if (tab == ListeningTab.PLAYLISTS) playlistId = id
            },
        )
    }
    deletePlaylist?.let { selected ->
        ListeningDeleteDialog(selected, model,
            onDismiss = { deletePlaylist = null },
            onDeleted = { deletePlaylist = null; playlistId = null },
        )
    }
}

@Composable
private fun IndexListeningStatus(
    title: String?, catalogError: String?, onRetry: () -> Unit, onBack: () -> Unit, onClear: (() -> Unit)?,
) {
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title?.let { "سورة $it" } ?: "قارئ الفهرس الافتراضي", style = MaterialTheme.typography.titleLarge)
        if (catalogError == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("جارٍ التحقّق من التلاوات المتاحة…", style = MaterialTheme.typography.bodySmall)
        } else {
            ListeningStatus(catalogError, onRetry)
            if (onClear != null) {
                TextButton(onClick = onClear, modifier = Modifier.heightIn(min = 48.dp)) { Text("إزالة القارئ الافتراضي") }
            }
        }
        TextButton(onClick = onBack, modifier = Modifier.heightIn(min = 48.dp)) { Text("إلغاء") }
    }
}

@Composable
private fun ListeningTelevision(studio: BayanViewModel, repo: QuranRepository?, onBack: () -> Unit) {
    var creating by rememberSaveable { mutableStateOf(false) }
    if (repo == null) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ReferenceHeader("تلفاز القرآن", onBack = onBack)
            val error = studio.startupError
            if (error == null) {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                Text("تهيئة فهرس التلفاز…", Modifier.padding(horizontal = 16.dp))
            } else ListeningStatus(error) {
                studio.refreshConnection()
                studio.loadQuran()
            }
        }
    } else if (creating) {
        TelevisionSetupScreen(studio, repo,
            onStart = { queue, name -> studio.saveAndStartTelevision(queue, name) { creating = false } },
            onBack = { creating = false },
            onDownload = { queue, name -> studio.downloadTelevision(queue, name); creating = false })
    } else {
        TelevisionLibraryScreen(studio, repo, studio.televisionLibraryState,
            onCreate = { creating = true }, onOpenCycle = studio::openTelevisionCycle,
            onResume = { studio.televisionLibrary?.resume(it) }, onCancel = { studio.televisionLibrary?.cancel() },
            onRemove = { studio.televisionLibrary?.remove(it) },
            onRemoveDownload = { id, chapter -> studio.televisionLibrary?.removeDownload(id, chapter) }, onBack = onBack)
    }
}

private data class ListeningDestination(
    val label: String, val icon: ImageVector, val selected: Boolean, val tag: String, val action: () -> Unit,
)
