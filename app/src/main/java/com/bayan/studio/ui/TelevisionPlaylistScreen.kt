package com.bayan.studio.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.bayan.studio.ui.listening.*

/** Every entry point uses the same fullscreen controls, scene and editor. */
@Composable
internal fun TelevisionPlaybackScreen(vm: BayanViewModel, scene: @Composable (Modifier) -> Unit) {
    val repo = vm.repository ?: return
    if (!vm.televisionFullscreen && vm.editor != null) {
        StudioEditor(vm, repo, scene)
        return
    }
    TelevisionScreen(vm.televisionDisplayState, vm::showTelevisionTools, vm::retryTelevision,
        vm::stopTelevision, vm.televisionPortrait, vm.televisionKeepScreenOn,
        vm::toggleTelevisionOrientation, vm::toggleTelevisionKeepScreenOn,
        vm.previewPlaying, vm::toggleTelevisionPlayback,
        preview = { modifier ->
            if (vm.televisionIsRecording) TelevisionRecordingScene(vm, modifier) else scene(modifier)
        },
        queueLabel = vm.televisionPlaylistName?.let { "$it · ${arabic(vm.televisionPlaylistIndex + 1)} / ${arabic(vm.televisionQueueSize)}" },
        onPrevious = vm::previousTelevisionTrack.takeIf { vm.televisionPlaylistIndex > 0 },
        onNext = vm::nextTelevisionTrack.takeIf { vm.televisionPlaylistIndex + 1 < vm.televisionQueueSize },
        audioReady = vm.televisionIsRecording)
}

/** An untimed recording stays audible without manufacturing Quran timings. */
@Composable
private fun TelevisionRecordingScene(vm: BayanViewModel, modifier: Modifier) {
    val model = vm.listening
    val track = model.playback.track ?: return
    Column(modifier.safeDrawingPadding().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally) {
        ListeningReciterAvatar(model.portraitFor(track), Modifier.size(80.dp))
        Text(track.displayTitle(), style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center,
            color = androidx.compose.ui.graphics.Color.White)
        Text("${track.readerName} · ${track.sourceName}", color = androidx.compose.ui.graphics.Color.White,
            style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        Text("تلاوة صوتية · لا يتوفر توقيت متوافق للعرض", color = androidx.compose.ui.graphics.Color.LightGray,
            style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
    }
}
