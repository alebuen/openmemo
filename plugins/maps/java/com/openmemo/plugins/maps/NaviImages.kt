package com.openmemo.plugins.maps

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path

/** Draws the two images the glasses navigation screen waits for: a turn arrow and a dark overview strip. */
object NaviImages {
    fun smallArrow(picId: Int): ByteArray {
        val bmp = Bitmap.createBitmap(NaviBitmapEncoder.SMALL_W, NaviBitmapEncoder.SMALL_H, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.BLACK)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.GREEN; style = Paint.Style.FILL }
        c.save()
        c.translate(bmp.width / 2f, bmp.height / 2f)
        c.rotate(rotationFor(picId))
        // Upward arrow centred on the origin
        c.drawPath(Path().apply {
            moveTo(0f, -42f); lineTo(30f, -8f); lineTo(10f, -8f); lineTo(10f, 40f)
            lineTo(-10f, 40f); lineTo(-10f, -8f); lineTo(-30f, -8f); close()
        }, paint)
        c.restore()
        return encode(bmp)
    }

    /** Overview strip (600x160): next instruction in large text, since we have no map tiles. */
    fun overview(hud: NaviHud): ByteArray {
        val bmp = Bitmap.createBitmap(NaviBitmapEncoder.OVERVIEW_W, NaviBitmapEncoder.OVERVIEW_H, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.BLACK)
        val big = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.GREEN; textSize = 44f; isFakeBoldText = true }
        val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.GREEN; textSize = 30f }
        // Distance changes every few meters and is already shown at the top, so it is not drawn here.
        c.drawText(hud.instruction.take(26), 16f, 60f, big)
        c.drawText(hud.instruction.drop(26).take(36), 16f, 104f, small)
        c.drawText(listOf(hud.remainingDistance, hud.remainingTime).filter { it.isNotBlank() }.joinToString(" · "), 16f, 148f, small)
        return encode(bmp)
    }

    private fun rotationFor(picId: Int) = when (picId) {
        2 -> -90f
        15 -> 90f
        6, 28 -> -40f
        19, 30 -> 40f
        32 -> 180f
        else -> 0f
    }

    private fun encode(bmp: Bitmap): ByteArray {
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        bmp.recycle()
        return NaviBitmapEncoder.encode(px)
    }
}
