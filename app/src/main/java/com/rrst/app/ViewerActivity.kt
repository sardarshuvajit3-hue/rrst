package com.rrst.app

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.os.Bundle
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors

class ViewerActivity : Activity() {

    private lateinit var imageView: ImageView
    private var socket: Socket? = null
    private var output: DataOutputStream? = null
    private val sender = Executors.newSingleThreadExecutor()

    @Volatile private var lastBitmap: Bitmap? = null
    @Volatile private var running = true

    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val host = intent.getStringExtra("host") ?: ""

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL

        imageView = ImageView(this)
        imageView.scaleType = ImageView.ScaleType.FIT_CENTER
        root.addView(
            imageView,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        )

        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.addView(barButton("Back") { sendGlobal(1) })
        bar.addView(barButton("Home") { sendGlobal(2) })
        bar.addView(barButton("Recents") { sendGlobal(3) })
        bar.addView(barButton("Close") { finish() })
        root.addView(
            bar,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        setContentView(root)

        imageView.setOnTouchListener { _, ev ->
            if (ev.action == MotionEvent.ACTION_DOWN) {
                downX = ev.x
                downY = ev.y
                downTime = ev.eventTime
            } else if (ev.action == MotionEvent.ACTION_UP) {
                val a = toNorm(downX, downY)
                val b = toNorm(ev.x, ev.y)
                if (a != null && b != null) {
                    sendTouch(a, b, (ev.eventTime - downTime).toInt())
                }
            }
            true
        }

        Thread { connectAndRead(host) }.start()
    }

    private fun barButton(text: String, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = text
        b.setOnClickListener { onClick() }
        b.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        return b
    }

    private fun connectAndRead(host: String) {
        try {
            val s = Socket()
            s.connect(InetSocketAddress(host, ShareService.PORT), 5000)
            s.tcpNoDelay = true
            socket = s
            output = DataOutputStream(BufferedOutputStream(s.getOutputStream()))
            val input = DataInputStream(BufferedInputStream(s.getInputStream(), 65536))
            while (running) {
                val len = input.readInt()
                if (len <= 0 || len > 5000000) break
                val buf = ByteArray(len)
                input.readFully(buf)
                val bmp = BitmapFactory.decodeByteArray(buf, 0, len) ?: continue
                lastBitmap = bmp
                runOnUiThread { imageView.setImageBitmap(bmp) }
            }
        } catch (e: Exception) {
            if (running) {
                runOnUiThread {
                    Toast.makeText(this, "Connection failed or lost", Toast.LENGTH_LONG).show()
                }
            }
        }
        runOnUiThread { if (running) finish() }
    }

    private fun toNorm(x: Float, y: Float): FloatArray? {
        val bmp = lastBitmap ?: return null
        val inv = Matrix()
        if (!imageView.imageMatrix.invert(inv)) return null
        val pts = floatArrayOf(x, y)
        inv.mapPoints(pts)
        val nx = pts[0] / bmp.width
        val ny = pts[1] / bmp.height
        if (nx < 0f || nx > 1f || ny < 0f || ny > 1f) return null
        return floatArrayOf(nx, ny)
    }

    private fun sendTouch(a: FloatArray, b: FloatArray, durationMs: Int) {
        sender.execute {
            try {
                val out = output ?: return@execute
                out.writeByte(1)
                out.writeFloat(a[0])
                out.writeFloat(a[1])
                out.writeFloat(b[0])
                out.writeFloat(b[1])
                out.writeInt(durationMs)
                out.flush()
            } catch (e: Exception) {
            }
        }
    }

    private fun sendGlobal(action: Int) {
        sender.execute {
            try {
                val out = output ?: return@execute
                out.writeByte(2)
                out.writeInt(action)
                out.flush()
            } catch (e: Exception) {
            }
        }
    }

    override fun onDestroy() {
        running = false
        try {
            socket?.close()
        } catch (e: Exception) {
        }
        sender.shutdownNow()
        super.onDestroy()
    }
}
