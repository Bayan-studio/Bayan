package com.bayan.studio.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** Single-color vector silhouettes; the active theme supplies their tint. */
internal object SupportIcons {
    val Binance: ImageVector = ImageVector.Builder("Binance", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(12f,2f); lineTo(17f,7f); lineTo(14.8f,9.2f); lineTo(12f,6.4f); lineTo(9.2f,9.2f); lineTo(7f,7f); close()
            moveTo(2f,12f); lineTo(5.1f,8.9f); lineTo(8.2f,12f); lineTo(5.1f,15.1f); close()
            moveTo(22f,12f); lineTo(18.9f,8.9f); lineTo(15.8f,12f); lineTo(18.9f,15.1f); close()
            moveTo(12f,9f); lineTo(15f,12f); lineTo(12f,15f); lineTo(9f,12f); close()
            moveTo(12f,22f); lineTo(7f,17f); lineTo(9.2f,14.8f); lineTo(12f,17.6f); lineTo(14.8f,14.8f); lineTo(17f,17f); close()
        }
    }.build()
    val Patreon: ImageVector = ImageVector.Builder("Patreon", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(2f,3f); lineTo(6f,3f); lineTo(6f,22f); lineTo(2f,22f); close()
            moveTo(22f,9f); curveTo(22f,13.4f,18.8f,16f,15f,16f); curveTo(11.2f,16f,8f,13.4f,8f,9f)
            curveTo(8f,4.6f,11.2f,2f,15f,2f); curveTo(18.8f,2f,22f,4.6f,22f,9f); close()
        }
    }.build()
    val Coffee: ImageVector = ImageVector.Builder("Buy me a coffee", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(5f,6f); lineTo(18f,6f); lineTo(17f,20f); lineTo(7f,20f); close()
            moveTo(4f,3f); lineTo(19f,3f); lineTo(20f,5f); lineTo(3f,5f); close()
        }
        path(stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(18f,7f); lineTo(20f,7f); curveTo(23f,7f,22f,13f,18f,13f)
        }
    }.build()
    val Discord: ImageVector = ImageVector.Builder("Discord", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.Black), pathFillType = androidx.compose.ui.graphics.PathFillType.EvenOdd) {
            moveTo(6f,5f); lineTo(9f,4f); lineTo(10f,6f); lineTo(14f,6f); lineTo(15f,4f); lineTo(18f,5f)
            curveTo(21f,9f,22f,14f,21f,17f); lineTo(17f,19f); lineTo(15f,16f)
            curveTo(13f,17f,11f,17f,9f,16f); lineTo(7f,19f); lineTo(3f,17f)
            curveTo(2f,14f,3f,9f,6f,5f); close()
            moveTo(10f,11.5f); curveTo(10f,13.5f,7f,13.5f,7f,11.5f); curveTo(7f,9.5f,10f,9.5f,10f,11.5f); close()
            moveTo(17f,11.5f); curveTo(17f,13.5f,14f,13.5f,14f,11.5f); curveTo(14f,9.5f,17f,9.5f,17f,11.5f); close()
        }
    }.build()
    val Instagram: ImageVector = ImageVector.Builder("Instagram", 24.dp, 24.dp, 24f, 24f).apply {
        path(stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(7f,3f); lineTo(17f,3f); curveTo(19.2f,3f,21f,4.8f,21f,7f); lineTo(21f,17f)
            curveTo(21f,19.2f,19.2f,21f,17f,21f); lineTo(7f,21f); curveTo(4.8f,21f,3f,19.2f,3f,17f)
            lineTo(3f,7f); curveTo(3f,4.8f,4.8f,3f,7f,3f); close()
            moveTo(16f,12f); curveTo(16f,14.2f,14.2f,16f,12f,16f); curveTo(9.8f,16f,8f,14.2f,8f,12f)
            curveTo(8f,9.8f,9.8f,8f,12f,8f); curveTo(14.2f,8f,16f,9.8f,16f,12f); close()
        }
        path(fill = SolidColor(Color.Black)) {
            moveTo(18.5f,6.5f); curveTo(18.5f,7.8f,16.5f,7.8f,16.5f,6.5f); curveTo(16.5f,5.2f,18.5f,5.2f,18.5f,6.5f); close()
        }
    }.build()
}
