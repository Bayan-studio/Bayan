package com.bayan.studio.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Owners notify after publishing or removing a verified recording. The files remain authoritative. */
internal object DeviceRecordingChanges {
    private val changes = MutableStateFlow(0L)
    val revision = changes.asStateFlow()
    fun changed() = changes.update { it + 1 }
}
