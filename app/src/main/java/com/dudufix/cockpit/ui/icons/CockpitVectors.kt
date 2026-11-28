package com.dudufix.cockpit.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Vector-only automotive icon set (zero emoji, zero bitmap assets).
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

    val Swap: ImageVector by lazy {
        vectorIcon("Swap") {
            path(
                stroke = stroke,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(7f, 16f)
                lineTo(3f, 12f)
                lineTo(7f, 8f)
                moveTo(3f, 12f)
                lineTo(21f, 12f)
                moveTo(17f, 8f)
                lineTo(21f, 12f)
                lineTo(17f, 16f)
            }
        }
    }

    val Music: ImageVector by lazy {
        vectorIcon("Music") {
            path(
                stroke = stroke,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(9f, 18f)
                lineTo(9f, 5f)
                lineTo(20f, 3f)
                lineTo(20f, 16f)
                moveTo(9f, 9f)
                lineTo(20f, 7f)
                moveTo(6f, 20f)
                arcTo(3f, 3f, 0f, true, true, 6f, 14f)
                arcTo(3f, 3f, 0f, true, true, 6f, 20f)
                moveTo(17f, 18f)
                arcTo(3f, 3f, 0f, true, true, 17f, 12f)
                arcTo(3f, 3f, 0f, true, true, 17f, 18f)
            }
        }
    }

    val Navigation: ImageVector by lazy {
        vectorIcon("Navigation") {
            path(
                stroke = stroke,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(3f, 11f)
                lineTo(21f, 3f)
                lineTo(13f, 21f)
                lineTo(11f, 13f)
                close()
            }
        }
    }

    val Thermometer: ImageVector by lazy {
        vectorIcon("Thermometer") {
            path(
                stroke = stroke,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(14f, 14.76f)
                verticalLineTo(5f)
                arcTo(2f, 2f, 0f, false, false, 10f, 5f)
                verticalLineTo(14.76f)
                arcTo(4f, 4f, 0f, true, false, 14f, 14.76f)
                close()
            }
        }
    }

    val WeatherSun: ImageVector by lazy {
        vectorIcon("WeatherSun") {
            path(
                stroke = stroke,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(12f, 16f)
                arcTo(4f, 4f, 0f, true, true, 12f, 8f)
                arcTo(4f, 4f, 0f, true, true, 12f, 16f)
                moveTo(12f, 2f)
                verticalLineTo(4f)
                moveTo(12f, 20f)
                verticalLineTo(22f)
                moveTo(4.93f, 4.93f)
                lineTo(6.34f, 6.34f)
                moveTo(17.66f, 17.66f)
                lineTo(19.07f, 19.07f)
                moveTo(2f, 12f)
                horizontalLineTo(4f)
                moveTo(20f, 12f)
                horizontalLineTo(22f)
                moveTo(6.34f, 17.66f)
                lineTo(4.93f, 19.07f)
                moveTo(19.07f, 4.93f)
                lineTo(17.66f, 6.34f)
            }
        }
    }

    val WeatherCloud: ImageVector by lazy {
        vectorIcon("WeatherCloud") {
            path(
                stroke = stroke,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(17.5f, 19f)
                horizontalLineTo(7f)
                arcTo(5f, 5f, 0f, true, true, 8.2f, 9.15f)
                arcTo(6f, 6f, 0f, true, true, 19.8f, 11.4f)
                arcTo(3.8f, 3.8f, 0f, false, true, 17.5f, 19f)
                close()
            }
        }
    }

    val WeatherRain: ImageVector by lazy {
        vectorIcon("WeatherRain") {
            path(
                stroke = stroke,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(17f, 15f)
                horizontalLineTo(7f)
                arcTo(4.5f, 4.5f, 0f, true, true, 8.1f, 6.15f)
                arcTo(5.5f, 5.5f, 0f, true, true, 19f, 8.5f)
                arcTo(3.5f, 3.5f, 0f, false, true, 17f, 15f)
                close()
                moveTo(8f, 18f)
                lineTo(7f, 21f)
                moveTo(12f, 18f)
                lineTo(11f, 21f)
                moveTo(16f, 18f)
                lineTo(15f, 21f)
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

    val Play: ImageVector by lazy {
        vectorIcon("Play") {
            path(fill = stroke) {
                moveTo(6f, 4f)
                lineTo(20f, 12f)
                lineTo(6f, 20f)
                close()
            }
        }
    }

    val Pause: ImageVector by lazy {
        vectorIcon("Pause") {
            path(fill = stroke) {
                moveTo(6f, 4f)
                horizontalLineTo(10f)
                verticalLineTo(20f)
                horizontalLineTo(6f)
                close()
                moveTo(14f, 4f)
                horizontalLineTo(18f)
                verticalLineTo(20f)
                horizontalLineTo(14f)
                close()
            }
        }
    }

    val SkipPrev: ImageVector by lazy {
        vectorIcon("SkipPrev") {
            path(
                stroke = stroke,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(19f, 20f)
                lineTo(9f, 12f)
                lineTo(19f, 4f)
                close()
                moveTo(5f, 19f)
                verticalLineTo(5f)
            }
        }
    }

    val SkipNext: ImageVector by lazy {
        vectorIcon("SkipNext") {
            path(
                stroke = stroke,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(5f, 4f)
                lineTo(15f, 12f)
                lineTo(5f, 20f)
                close()
                moveTo(19f, 5f)
                verticalLineTo(19f)
            }
        }
    }

    val Overlay: ImageVector by lazy {
        vectorIcon("Overlay") {
            path(
                stroke = stroke,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(3f, 5f)
                horizontalLineTo(21f)
                verticalLineTo(19f)
                horizontalLineTo(3f)
                close()
                moveTo(13f, 8f)
                horizontalLineTo(19f)
                verticalLineTo(12f)
                horizontalLineTo(13f)
                close()
            }
        }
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
