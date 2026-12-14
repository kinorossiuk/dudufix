package com.dudufix.cockpit.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Vector-only automotive icon set (zero emoji, zero bitmap assets). Only the
 * icons the cockpit actually references are kept.
 */
object CockpitVectors {
    private val stroke = SolidColor(Color.Black)

    val SplitPane: ImageVector by lazy {
        vectorIcon("SplitPane") {
            path(
                stroke = stroke,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(3f, 5f)
                lineTo(21f, 5f)
                lineTo(21f, 19f)
                lineTo(3f, 19f)
                close()
                moveTo(10f, 5f)
                lineTo(10f, 19f)
            }
        }
    }

    val Bluetooth: ImageVector by lazy {
        vectorIcon("Bluetooth") {
            path(
                stroke = stroke,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(7f, 7f)
                lineTo(17f, 17f)
                lineTo(12f, 22f)
                verticalLineTo(2f)
                lineTo(17f, 7f)
                lineTo(7f, 17f)
            }
        }
    }

    val AlertTriangle: ImageVector by lazy {
        vectorIcon("AlertTriangle") {
            path(
                stroke = stroke,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(10.29f, 3.86f)
                lineTo(1.82f, 18f)
                arcTo(2f, 2f, 0f, false, false, 3.53f, 21f)
                horizontalLineTo(20.47f)
                arcTo(2f, 2f, 0f, false, false, 22.18f, 18f)
                lineTo(13.71f, 3.86f)
                arcTo(2f, 2f, 0f, false, false, 10.29f, 3.86f)
                close()
                moveTo(12f, 9f)
                verticalLineTo(13f)
                moveTo(12f, 17f)
                horizontalLineTo(12.01f)
            }
        }
    }

    val Refresh: ImageVector by lazy {
        vectorIcon("Refresh") {
            path(
                stroke = stroke,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(21f, 3f)
                verticalLineTo(8f)
                horizontalLineTo(16f)
                moveTo(3f, 21f)
                verticalLineTo(16f)
                horizontalLineTo(8f)
                moveTo(20.49f, 9f)
                arcTo(9f, 9f, 0f, false, false, 5.64f, 5.64f)
                lineTo(3f, 8f)
                moveTo(3.51f, 15f)
                arcTo(9f, 9f, 0f, false, false, 18.36f, 18.36f)
                lineTo(21f, 16f)
            }
        }
    }

    val ObdConnector: ImageVector by lazy {
        lineIcon("ObdConnector") {
            moveTo(3f, 6f)
            lineTo(21f, 6f)
            lineTo(19f, 15f)
            lineTo(5f, 15f)
            close()
            moveTo(12f, 15f)
            verticalLineTo(21f)
            moveTo(8f, 10f)
            horizontalLineTo(8.1f)
            moveTo(12f, 10f)
            horizontalLineTo(12.1f)
            moveTo(16f, 10f)
            horizontalLineTo(16.1f)
        }
    }

    val Display: ImageVector by lazy {
        lineIcon("Display") {
            moveTo(3f, 4f)
            lineTo(21f, 4f)
            lineTo(21f, 16f)
            lineTo(3f, 16f)
            close()
            moveTo(12f, 16f)
            verticalLineTo(21f)
            moveTo(8f, 21f)
            horizontalLineTo(16f)
        }
    }

    val Microphone: ImageVector by lazy {
        lineIcon("Microphone") {
            moveTo(9f, 6f)
            arcTo(3f, 3f, 0f, false, true, 15f, 6f)
            verticalLineTo(11f)
            arcTo(3f, 3f, 0f, false, true, 9f, 11f)
            close()
            moveTo(6f, 11f)
            arcTo(6f, 6f, 0f, false, false, 18f, 11f)
            moveTo(12f, 17f)
            verticalLineTo(21f)
            moveTo(9f, 21f)
            horizontalLineTo(15f)
        }
    }

    val Shield: ImageVector by lazy {
        lineIcon("Shield") {
            moveTo(12f, 3f)
            lineTo(20f, 6f)
            verticalLineTo(12f)
            curveTo(20f, 16f, 17f, 19f, 12f, 21f)
            curveTo(7f, 19f, 4f, 16f, 4f, 12f)
            verticalLineTo(6f)
            close()
            moveTo(9f, 12f)
            lineTo(11f, 14f)
            lineTo(15f, 10f)
        }
    }

    val QrCode: ImageVector by lazy {
        lineIcon("QrCode") {
            moveTo(3f, 3f)
            horizontalLineTo(10f)
            verticalLineTo(10f)
            horizontalLineTo(3f)
            close()
            moveTo(14f, 3f)
            horizontalLineTo(21f)
            verticalLineTo(10f)
            horizontalLineTo(14f)
            close()
            moveTo(3f, 14f)
            horizontalLineTo(10f)
            verticalLineTo(21f)
            horizontalLineTo(3f)
            close()
            moveTo(14f, 14f)
            horizontalLineTo(17f)
            verticalLineTo(17f)
            horizontalLineTo(14f)
            close()
            moveTo(18f, 18f)
            horizontalLineTo(21f)
            verticalLineTo(21f)
            horizontalLineTo(18f)
            close()
            moveTo(18f, 14f)
            horizontalLineTo(21f)
            moveTo(14f, 18f)
            verticalLineTo(21f)
        }
    }

    private fun lineIcon(
        name: String,
        draw: PathBuilder.() -> Unit
    ): ImageVector = vectorIcon(name) {
        path(
            stroke = stroke,
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = draw
        )
    }

    private fun vectorIcon(
        name: String,
        block: ImageVector.Builder.() -> Unit
    ): ImageVector {
        return ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply(block).build()
    }
}
