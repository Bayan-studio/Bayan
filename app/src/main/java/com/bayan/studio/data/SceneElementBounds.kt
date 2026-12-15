package com.bayan.studio.data

/** Actual scene-space bounds, independent of RTL and of the preview's letterboxing. */
data class SceneElementBounds(val id: String, val ayah: Int? = null,
    val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun contains(x: Float, y: Float): Boolean = x in left..right && y in top..bottom
    fun union(other: SceneElementBounds): SceneElementBounds = copy(left = minOf(left, other.left),
        top = minOf(top, other.top), right = maxOf(right, other.right), bottom = maxOf(bottom, other.bottom))
}
