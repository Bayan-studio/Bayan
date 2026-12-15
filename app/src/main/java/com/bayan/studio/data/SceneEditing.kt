package com.bayan.studio.data

/** Complete local recordings can include real quiet after the final published word. */
fun StudioProject.sourceEndMs(): Long = maxOf(frames.maxOfOrNull { it.endMs } ?: leadInMs,
    (sourceAudioPages.maxOfOrNull { it.startMs + it.durationMs } ?: 0L) + leadInMs)
fun StudioProject.durationMs(): Long = (sourceEndMs() + tailOutMs).coerceAtLeast(1L)
fun StudioMedia.effectiveEnd(project:StudioProject):Long = if(endAtProjectEnd)project.durationMs() else endMs
fun StudioProject.resolvedLayerOrder(): List<String> {
    val known = mediaLayers.map { it.id }.toSet() + "verse"
    return (layerOrder + mediaLayers.map { it.id } + "verse").filter { it in known }.distinct()
}
