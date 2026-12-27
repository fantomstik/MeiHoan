package com.meihoan.editor.engine

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.max
import kotlin.math.min

object InpaintEngine {

    fun removeMaskedRegionOffline(src: Bitmap, maskBitmap: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val scaledMask = if (maskBitmap.width == w && maskBitmap.height == h) {
            maskBitmap
        } else {
            Bitmap.createScaledBitmap(maskBitmap, w, h, false)
        }

        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)
        val maskPx = IntArray(w * h)
        scaledMask.getPixels(maskPx, 0, w, 0, 0, w, h)
        if (scaledMask != maskBitmap) scaledMask.recycle()

        val toFill = BooleanArray(w * h)
        var minX = w; var maxX = 0; var minY = h; var maxY = 0
        var count = 0
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                if (Color.alpha(maskPx[row + x]) > 25) {
                    toFill[row + x] = true
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                    count++
                }
            }
        }

        if (count == 0) return src.copy(Bitmap.Config.ARGB_8888, true)

        val pad = 4
        val bx0 = max(1, minX - pad)
        val bx1 = min(w - 2, maxX + pad)
        val by0 = max(1, minY - pad)
        val by1 = min(h - 2, maxY + pad)

        val remaining = toFill.clone()
        var remCount = count
        val nextFill = IntArray(w * h)
        var iter = 0
        val maxPeel = max(bx1 - bx0, by1 - by0) + 10

        while (remCount > 0 && iter < maxPeel) {
            iter++
            val newlyFilled = ArrayList<Int>()
            for (y in by0..by1) {
                val row = y * w
                for (x in bx0..bx1) {
                    val idx = row + x
                    if (!remaining[idx]) continue
                    var sr = 0; var sg = 0; var sb = 0; var n = 0
                    val neighbors = intArrayOf(idx - 1, idx + 1, idx - w, idx + w, idx - w - 1, idx - w + 1, idx + w - 1, idx + w + 1)
                    for (nb in neighbors) {
                        if (!remaining[nb]) {
                            val c = pixels[nb]
                            sr += Color.red(c)
                            sg += Color.green(c)
                            sb += Color.blue(c)
                            n++
                        }
                    }
                    if (n > 0) {
                        nextFill[idx] = Color.argb(255, sr / n, sg / n, sb / n)
                        newlyFilled.add(idx)
                    }
                }
            }
            if (newlyFilled.isEmpty()) break
            for (idx in newlyFilled) {
                pixels[idx] = nextFill[idx]
                remaining[idx] = false
                remCount--
            }
        }

        val temp = pixels.clone()
        repeat(16) {
            for (y in by0..by1) {
                val row = y * w
                for (x in bx0..bx1) {
                    val idx = row + x
                    if (!toFill[idx]) continue
                    val cL = pixels[idx - 1]
                    val cR = pixels[idx + 1]
                    val cU = pixels[idx - w]
                    val cD = pixels[idx + w]
                    val r = (Color.red(cL) + Color.red(cR) + Color.red(cU) + Color.red(cD)) / 4
                    val g = (Color.green(cL) + Color.green(cR) + Color.green(cU) + Color.green(cD)) / 4
                    val b = (Color.blue(cL) + Color.blue(cR) + Color.blue(cU) + Color.blue(cD)) / 4
                    temp[idx] = Color.argb(255, r, g, b)
                }
            }
            for (y in by0..by1) {
                val row = y * w
                for (x in bx0..bx1) {
                    val idx = row + x
                    if (toFill[idx]) pixels[idx] = temp[idx]
                }
            }
        }

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        return out
    }
}
