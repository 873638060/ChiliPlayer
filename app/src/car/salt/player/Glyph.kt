package car.salt.player

import android.graphics.*
import android.graphics.drawable.Drawable

internal class Glyph : android.graphics.drawable.Drawable {
    @JvmField val kind: String
    @JvmField val color: Int
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    constructor(kind: String, color: Int) {
        this.kind = kind
        this.color = color
    }

    override fun draw(canvas: Canvas) {
        canvas.save()
        canvas.translate((getBounds().left).toFloat(), (getBounds().top).toFloat())
        canvas.scale(getBounds().width() / 24f, getBounds().height() / 24f)
        paint.setStyle(Paint.Style.FILL)
        paint.setColor(color)
        paint.setStrokeWidth(1.7f)
        paint.setStrokeCap(Paint.Cap.ROUND)
        path.rewind()
        when (kind) {
            "songs" -> {
                canvas.drawOval(2f, 15f, 9f, 21f, paint)
                canvas.drawOval(13f, 12f, 20f, 18f, paint)
                canvas.drawLine(8f, 18f, 8f, 6f, paint)
                canvas.drawLine(19f, 15f, 19f, 3f, paint)
                canvas.drawLine(8f, 6f, 19f, 3f, paint)
            }
            "scan" -> {
                for (i in 0 until 4) {
                    canvas.save()
                    canvas.rotate((i * 90).toFloat(), 12f, 12f)
                    canvas.drawLine(3f, 8f, 3f, 3f, paint)
                    canvas.drawLine(3f, 3f, 8f, 3f, paint)
                    canvas.restore()
                }
                canvas.drawLine(5f, 12f, 19f, 12f, paint)
            }
            "server" -> {
                paint.setStyle(Paint.Style.STROKE)
                for (y in 3..13 step 10) {
                    canvas.drawRoundRect(2f, (y).toFloat(), 22f, (y + 8).toFloat(), 2f, 2f, paint)
                    canvas.drawCircle(6f, (y + 4).toFloat(), 0.8f, paint)
                    canvas.drawLine(12f, (y + 4).toFloat(), 18f, (y + 4).toFloat(), paint)
                }
            }
            "settings" -> {
                paint.setStyle(Paint.Style.STROKE)
                canvas.drawCircle(12f, 12f, 6f, paint)
                canvas.drawCircle(12f, 12f, 2f, paint)
                for (i in 0 until 8) {
                    canvas.save()
                    canvas.rotate((i * 45).toFloat(), 12f, 12f)
                    canvas.drawLine(12f, 3f, 12f, 6f, paint)
                    canvas.restore()
                }
            }
            "select" -> {
                paint.setStyle(Paint.Style.STROKE)
                canvas.drawRoundRect(3f, 3f, 21f, 21f, 2f, 2f, paint)
                canvas.drawLine(7f, 12f, 10f, 15f, paint)
                canvas.drawLine(10f, 15f, 17f, 8f, paint)
            }
            "addNext" -> {
                canvas.drawLine(3f, 7f, 12f, 7f, paint)
                canvas.drawLine(3f, 12f, 12f, 12f, paint)
                canvas.drawLine(3f, 17f, 9f, 17f, paint)
                canvas.drawLine(18f, 11f, 18f, 21f, paint)
                canvas.drawLine(13f, 16f, 23f, 16f, paint)
            }
            "chevron" -> {
                canvas.drawLine(9f, 5f, 16f, 12f, paint)
                canvas.drawLine(16f, 12f, 9f, 19f, paint)
            }
            "theme" -> {
                paint.setStyle(Paint.Style.STROKE)
                canvas.drawCircle(12f, 12f, 8f, paint)
                paint.setStyle(Paint.Style.FILL)
                canvas.drawArc(4f, 4f, 20f, 20f, 90f, 180f, true, paint)
            }
            "record", "recordSmall" -> {
                paint.setColor(0xff283238.toInt())
                canvas.drawCircle(12f, 12f, 10.2f, paint)
                if (kind.equals("record")) {
                    paint.setStyle(Paint.Style.STROKE)
                    paint.setStrokeWidth(0.18f)
                    paint.setColor(0xff798b93.toInt())
                    canvas.drawCircle(12f, 12f, 10.1f, paint)
                    paint.setColor(0xff43545c.toInt())
                    canvas.drawCircle(12f, 12f, 8.6f, paint)
                    canvas.drawCircle(12f, 12f, 7.0f, paint)
                    paint.setStyle(Paint.Style.FILL)
                }
                paint.setColor(color)
                canvas.drawCircle(12f, 12f, 3.6f, paint)
                paint.setColor(0xff192228.toInt())
                canvas.drawCircle(12f, 12f, 0.62f, paint)
            }
            "levels" -> {
                canvas.drawRoundRect(2f, 9f, 6.5f, 21f, 2f, 2f, paint)
                canvas.drawRoundRect(9.7f, 3f, 14.2f, 21f, 2f, 2f, paint)
                canvas.drawRoundRect(17.4f, 7f, 21.9f, 21f, 2f, 2f, paint)
            }
            "sort" -> {
                canvas.drawLine(6f, 3f, 6f, 21f, paint)
                canvas.drawLine(3f, 18f, 6f, 21f, paint)
                canvas.drawLine(9f, 18f, 6f, 21f, paint)
                canvas.drawLine(13f, 5f, 21f, 5f, paint)
                canvas.drawLine(13f, 11f, 19f, 11f, paint)
                canvas.drawLine(13f, 17f, 16f, 17f, paint)
            }
            "play" -> {
                path.moveTo(7f, 4f)
                path.lineTo(20f, 12f)
                path.lineTo(7f, 20f)
                path.close()
                canvas.drawPath(path, paint)
            }
            "pause" -> {
                canvas.drawRoundRect(6f, 4f, 10f, 20f, 1f, 1f, paint)
                canvas.drawRoundRect(14f, 4f, 18f, 20f, 1f, 1f, paint)
            }
            "next" -> {
                path.moveTo(5f, 5f)
                path.lineTo(16f, 12f)
                path.lineTo(5f, 19f)
                path.close()
                canvas.drawPath(path, paint)
                canvas.drawRect(17f, 5f, 19f, 19f, paint)
            }
            "previous" -> {
                path.moveTo(19f, 5f)
                path.lineTo(8f, 12f)
                path.lineTo(19f, 19f)
                path.close()
                canvas.drawPath(path, paint)
                canvas.drawRect(5f, 5f, 7f, 19f, paint)
            }
            "search" -> {
                paint.setStyle(Paint.Style.STROKE)
                canvas.drawCircle(10f, 10f, 6f, paint)
                canvas.drawLine(15f, 15f, 21f, 21f, paint)
            }
            "queue" -> {
                for (i in 0 until 3) {
                    canvas.drawCircle(4f, (6 + i * 6).toFloat(), 1f, paint)
                    canvas.drawLine(9f, (6 + i * 6).toFloat(), 21f, (6 + i * 6).toFloat(), paint)
                }
            }
            "more" -> {
                for (i in 0 until 3) {
                    canvas.drawCircle((5 + i * 7).toFloat(), 12f, 1.6f, paint)
                }
            }
            "back" -> {
                canvas.drawLine(5f, 9f, 12f, 16f, paint)
                canvas.drawLine(12f, 16f, 19f, 9f, paint)
            }
            "folder" -> {
                path.moveTo(2f, 6f)
                path.lineTo(10f, 6f)
                path.lineTo(12f, 8f)
                path.lineTo(22f, 8f)
                path.lineTo(22f, 20f)
                path.lineTo(2f, 20f)
                path.close()
                canvas.drawPath(path, paint)
            }
            "disc" -> {
                path.setFillType(Path.FillType.EVEN_ODD)
                path.addCircle(12f, 12f, 9f, Path.Direction.CW)
                path.addCircle(12f, 12f, 3f, Path.Direction.CW)
                canvas.drawPath(path, paint)
            }
            "info" -> {
                paint.setStyle(Paint.Style.STROKE)
                canvas.drawCircle(12f, 12f, 9f, paint)
                canvas.drawLine(12f, 11f, 12f, 17f, paint)
                paint.setStyle(Paint.Style.FILL)
                canvas.drawCircle(12f, 7f, 1f, paint)
            }
            "repeatOne", "repeat" -> {
                if (kind == "repeatOne") {
                    paint.textSize = 9f
                    paint.textAlign = Paint.Align.CENTER
                    canvas.drawText("1", 12f, 15f, paint)
                }
                paint.setStyle(Paint.Style.STROKE)
                canvas.drawLine(4f, 5f, 20f, 5f, paint)
                canvas.drawLine(20f, 19f, 4f, 19f, paint)
                canvas.drawLine(16f, 1f, 20f, 5f, paint)
                canvas.drawLine(8f, 23f, 4f, 19f, paint)
            }
            "shuffle" -> {
                paint.setStyle(Paint.Style.STROKE)
                paint.setStrokeWidth(2f)
                paint.setStrokeJoin(Paint.Join.ROUND)
                path.moveTo(2f, 6f)
                path.lineTo(5f, 6f)
                path.cubicTo(8.5f, 6f, 9f, 8f, 10f, 9.3f)
                path.moveTo(13.8f, 14.8f)
                path.quadTo(16f, 18f, 18f, 18f)
                path.lineTo(22f, 18f)
                path.moveTo(2f, 18f)
                path.lineTo(5f, 18f)
                path.cubicTo(10f, 18f, 13f, 6f, 18f, 6f)
                path.lineTo(22f, 6f)
                path.moveTo(19f, 3f)
                path.lineTo(22f, 6f)
                path.lineTo(19f, 9f)
                path.moveTo(19f, 15f)
                path.lineTo(22f, 18f)
                path.lineTo(19f, 21f)
                canvas.drawPath(path, paint)
            }
            else -> {
                paint.setStyle(Paint.Style.STROKE)
                canvas.drawCircle(12f, 12f, 7f, paint)
                canvas.drawLine(12f, 2f, 12f, 5f, paint)
                canvas.drawLine(12f, 19f, 12f, 22f, paint)
                canvas.drawLine(2f, 12f, 5f, 12f, paint)
                canvas.drawLine(19f, 12f, 22f, 12f, paint)
            }
        }
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {
    }

    override fun setColorFilter(filter: ColorFilter?) {
    }

    override fun getOpacity(): Int {
        return PixelFormat.TRANSLUCENT
    }
}
