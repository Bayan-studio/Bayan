package com.bayan.studio.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** Original vector drawings following the silhouettes in the user's reference screenshots. */
object ReferenceIcons {
    val Index: ImageVector by lazy {
        ImageVector.Builder("QuranIndex", 28.dp, 28.dp, 28f, 28f).apply {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 2.3f, strokeLineCap = StrokeCap.Round) {
                moveTo(2f, 6f); lineTo(18f, 6f); moveTo(2f, 14f); lineTo(18f, 14f); moveTo(2f, 22f); lineTo(18f, 22f)
            }
            path(fill = SolidColor(Color.Black)) {
                listOf(6f,14f,22f).forEach { y -> moveTo(26f,y); arcTo(3f,3f,0f,true,true,20f,y); arcTo(3f,3f,0f,true,true,26f,y); close() }
            }
        }.build()
    }
    val More: ImageVector by lazy {
        ImageVector.Builder("PersonCircle", 28.dp, 28.dp, 28f, 28f).apply {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.4f) {
                moveTo(26f,14f); arcTo(12f,12f,0f,true,true,2f,14f); arcTo(12f,12f,0f,true,true,26f,14f); close()
            }
            path(fill = SolidColor(Color.Black)) {
                moveTo(14f,5f); curveTo(8f,5f,8f,13f,11f,15f); lineTo(11f,18f); curveTo(7f,19f,5f,21f,5f,23f)
                curveTo(11f,27f,17f,27f,23f,23f); curveTo(23f,21f,21f,19f,17f,18f); lineTo(17f,15f); curveTo(20f,13f,20f,5f,14f,5f); close()
            }
        }.build()
    }
    val Studio: ImageVector by lazy {
        ImageVector.Builder("ChromaFilm", 28.dp, 28.dp, 28f, 28f).apply {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineJoin = StrokeJoin.Round) {
                moveTo(3f,4f); lineTo(25f,4f); lineTo(25f,24f); lineTo(3f,24f); close()
                moveTo(7f,4f); lineTo(7f,24f); moveTo(21f,4f); lineTo(21f,24f)
                listOf(9f,14f,19f).forEach { y -> moveTo(3f,y); lineTo(7f,y); moveTo(21f,y); lineTo(25f,y) }
            }
            path(fill = SolidColor(Color.Black)) { moveTo(11f,9f); lineTo(18f,14f); lineTo(11f,19f); close() }
        }.build()
    }
}
