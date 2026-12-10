package com.opmonitor.performance.ui

import android.app.Activity
import android.app.Dialog
import android.content.res.AssetFileDescriptor
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.hypot
import kotlin.random.Random

/** "Xin Ăn" QR popup with 2 ragged-dog memes, 3x dodging "éo cho" button, and MP4 celebration video. */
object DonateDialog {

    fun show(activity: Activity) {
        val dm = activity.resources.displayMetrics
        fun px(v: Int): Int = (v * dm.density + 0.5f).toInt()

        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCancelable(true)

        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(px(14), px(16), px(14), px(14))
            background = GradientDrawable().apply {
                setColor(0xFFFFFBF2.toInt())
                cornerRadius = px(20).toFloat()
                setStroke(px(2), 0xFFFFB300.toInt())
            }
        }

        val title = TextView(activity).apply {
            text = "XIN ĂN — ỦNG HỘ TÁC GIẢ"
            textSize = 15.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(0xFFD84315.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, px(10))
        }
        card.addView(title, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        val mediaRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        fun loadImg(path: String, wDp: Int, hDp: Int, padDp: Int = 0): ImageView {
            return ImageView(activity).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(px(padDp), px(padDp), px(padDp), px(padDp))
                runCatching {
                    activity.assets.open(path).use { BitmapFactory.decodeStream(it) }
                }.getOrNull()?.let { setImageBitmap(it) }
                layoutParams = LinearLayout.LayoutParams(px(wDp), px(hDp))
            }
        }

        val ivLeft = loadImg("donate/meme_left.jpg", 72, 72)
        val ivQr = loadImg("donate/qr.jpg", 184, 186, padDp = 4).apply {
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = px(10).toFloat()
                setStroke(px(1), 0xFFE0E0E0.toInt())
            }
            (layoutParams as LinearLayout.LayoutParams).apply {
                marginStart = px(6)
                marginEnd = px(6)
            }
        }
        val ivRight = loadImg("donate/meme_right.jpg", 72, 72)

        mediaRow.addView(ivLeft)
        mediaRow.addView(ivQr)
        mediaRow.addView(ivRight)
        card.addView(mediaRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        val arena = FrameLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                px(136)
            ).apply { topMargin = px(10) }
        }

        val btnYes = TextView(activity).apply {
            text = "ĐÃ BỐ THÍ"
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(px(18), px(11), px(18), px(11))
            background = GradientDrawable().apply {
                setColor(0xFF10B981.toInt())
                cornerRadius = px(14).toFloat()
                setStroke(px(2), 0xFF047857.toInt())
            }
        }
        arena.addView(btnYes, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            marginEnd = px(10)
            bottomMargin = px(12)
        })

        var dodgeCount = 0
        val btnNo = TextView(activity).apply {
            text = "éo cho"
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(px(18), px(11), px(18), px(11))
            background = GradientDrawable().apply {
                setColor(0xFF64748B.toInt())
                cornerRadius = px(14).toFloat()
                setStroke(px(2), 0xFF334155.toInt())
            }
        }
        arena.addView(btnNo, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.START
            marginStart = px(10)
            bottomMargin = px(12)
        })

        btnNo.setOnClickListener {
            if (dodgeCount < 3) {
                dodgeCount++
                val maxX = (arena.width - btnNo.width - px(8)).coerceAtLeast(px(8))
                val maxY = (arena.height - btnNo.height - px(8)).coerceAtLeast(px(8))
                val curX = btnNo.x
                val curY = btnNo.y
                var bestX = px(8).toFloat()
                var bestY = px(4).toFloat()
                var bestDist = -1f
                for (attempt in 0 until 24) {
                    val rx = Random.nextInt(px(4), maxX + 1).toFloat()
                    val ry = Random.nextInt(px(4), maxY + 1).toFloat()
                    val overlapsYes = rx < btnYes.x + btnYes.width + px(6) &&
                        rx + btnNo.width + px(6) > btnYes.x &&
                        ry < btnYes.y + btnYes.height + px(6) &&
                        ry + btnNo.height + px(6) > btnYes.y
                    if (overlapsYes) continue
                    val dist = hypot((rx - curX).toDouble(), (ry - curY).toDouble()).toFloat()
                    if (dist > bestDist) {
                        bestDist = dist
                        bestX = rx
                        bestY = ry
                    }
                    if (dist >= px(76)) break
                }
                btnNo.animate().x(bestX).y(bestY).setDuration(110).start()
            } else {
                dialog.dismiss()
            }
        }

        btnYes.setOnClickListener {
            dialog.dismiss()
            showThankYouVideo(activity)
        }

        card.addView(arena)
        dialog.setContentView(card)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout((dm.widthPixels * 0.94f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dialog.show()
    }

    private fun showThankYouVideo(activity: Activity) {
        val dm = activity.resources.displayMetrics
        fun px(v: Int): Int = (v * dm.density + 0.5f).toInt()

        val dialog = Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCancelable(true)

        val root = FrameLayout(activity).apply {
            setBackgroundColor(0xFF080B12.toInt())
        }

        val surfaceView = SurfaceView(activity)
        root.addView(surfaceView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
            Gravity.CENTER
        ))

        val topBar = FrameLayout(activity).apply {
            setPadding(px(16), px(36), px(16), px(14))
            setBackgroundColor(0x88000000.toInt())
        }
        val tvThanks = TextView(activity).apply {
            text = "CAM ON VI DA DEN"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(0xFFFFD54F.toInt())
            gravity = Gravity.CENTER_VERTICAL
        }
        topBar.addView(tvThanks, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.START or Gravity.CENTER_VERTICAL
        ))

        val btnSkip = TextView(activity).apply {
            text = "Bỏ qua"
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(px(16), px(8), px(16), px(8))
            background = GradientDrawable().apply {
                setColor(0xFFEF4444.toInt())
                cornerRadius = px(18).toFloat()
                setStroke(px(1), 0xFFFCA5A5.toInt())
            }
            setOnClickListener { dialog.dismiss() }
        }
        topBar.addView(btnSkip, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.END or Gravity.CENTER_VERTICAL
        ))

        root.addView(topBar, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        ))

        var player: MediaPlayer? = null
        var afd: AssetFileDescriptor? = null

        fun releasePlayer() {
            runCatching { player?.stop() }
            runCatching { player?.release() }
            player = null
            runCatching { afd?.close() }
            afd = null
        }

        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                runCatching {
                    val fd = activity.assets.openFd("donate/thankyou.mp4")
                    afd = fd
                    val mp = MediaPlayer().apply {
                        setDataSource(fd.fileDescriptor, fd.startOffset, fd.length)
                        setDisplay(holder)
                        isLooping = false
                        setOnVideoSizeChangedListener { _, vw, vh ->
                            if (vw > 0 && vh > 0 && root.width > 0 && root.height > 0) {
                                val scale = minOf(root.width.toFloat() / vw, root.height.toFloat() / vh)
                                val lp = surfaceView.layoutParams as FrameLayout.LayoutParams
                                lp.width = (vw * scale).toInt()
                                lp.height = (vh * scale).toInt()
                                surfaceView.layoutParams = lp
                            }
                        }
                        setOnPreparedListener { start() }
                        prepareAsync()
                    }
                    player = mp
                }
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                releasePlayer()
            }
        })

        dialog.setOnDismissListener { releasePlayer() }
        dialog.setContentView(root)
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        dialog.show()
    }
}
