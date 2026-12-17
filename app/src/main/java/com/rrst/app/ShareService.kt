package com.rrst.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.ServerSocket
import java.net.Socket

class ShareService : Service() {

    companion object {
        const val PORT = 8080
    }

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var serverSocket: ServerSocket? = null
    private var clientSocket: Socket? = null

    @Volatile private var output: DataOutputStream? = null
    @Volatile private var running = false
    private val writeLock = Any()
    private var lastFrame = 0L

    private var screenW = 0
    private var screenH = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == "STOP") {
            stopSelf()
            return START_NOT_STICKY
        }
        if (running) return START_NOT_STICKY

        startAsForeground()

        val code = intent.getIntExtra("code", 0)
        @Suppress("DEPRECATION")
        val data = intent.getParcelableExtra<Intent>("data")
        if (data == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        running = true
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = mpm.getMediaProjection(code, data)

        val thread = HandlerThread("capture")
        thread.start()
        captureThread = thread
        val handler = Handler(thread.looper)

        projection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopSelf()
            }
        }, handler)

        startCapture(handler)
        Thread { serverLoop() }.start()
        return START_NOT_STICKY
    }

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("share", "Screen sharing", NotificationManager.IMPORTANCE_LOW)
        )
        val n = Notification.Builder(this, "share")
            .setContentTitle("rrst is sharing your screen")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, n)
        }
    }

    private fun startCapture(handler: Handler) {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        screenW = dm.widthPixels
        screenH = dm.heightPixels

        val capW = (screenW / 2) / 2 * 2
        val capH = (screenH / 2) / 2 * 2

        val reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
        imageReader = reader

        reader.setOnImageAvailableListener({ r ->
            val image = try {
                r.acquireLatestImage()
            } catch (e: Exception) {
                null
            }
            if (image != null) {
                try {
                    val now = SystemClock.elapsedRealtime()
                    if (output != null && now - lastFrame >= 100) {
                        lastFrame = now
                        val plane = image.planes[0]
                        val pixelStride = plane.pixelStride
                        val rowPadding = plane.rowStride - pixelStride * capW
                        val wide = Bitmap.createBitmap(
                            capW + rowPadding / pixelStride, capH, Bitmap.Config.ARGB_8888
                        )
                        wide.copyPixelsFromBuffer(plane.buffer)
                        val bmp = if (rowPadding == 0) wide else Bitmap.createBitmap(wide, 0, 0, capW, capH)
                        val baos = ByteArrayOutputStream()
                        bmp.compress(Bitmap.CompressFormat.JPEG, 55, baos)
                        sendFrame(baos.toByteArray())
                    }
                } catch (e: Exception) {
                } finally {
                    image.close()
                }
            }
        }, handler)

        virtualDisplay = projection?.createVirtualDisplay(
            "rrst", capW, capH, dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface, null, handler
        )
    }

    private fun sendFrame(bytes: ByteArray) {
        val out = output ?: return
        try {
            synchronized(writeLock) {
                out.writeInt(bytes.size)
                out.write(bytes)
                out.flush()
            }
        } catch (e: Exception) {
            closeClient()
        }
    }

    private fun serverLoop() {
        try {
            val server = ServerSocket(PORT)
            serverSocket = server
            while (running) {
                val socket = server.accept()
                closeClient()
                socket.tcpNoDelay = true
                clientSocket = socket
                output = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), 65536))
                val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
                try {
                    readCommands(input)
                } catch (e: Exception) {
                }
                closeClient()
            }
        } catch (e: Exception) {
        }
    }

    private fun readCommands(input: DataInputStream) {
        while (running) {
            when (input.readByte().toInt()) {
                1 -> {
                    val x1 = input.readFloat()
                    val y1 = input.readFloat()
                    val x2 = input.readFloat()
                    val y2 = input.readFloat()
                    val dur = input.readInt()
                    TouchAccessibilityService.instance?.gesture(
                        x1 * screenW, y1 * screenH, x2 * screenW, y2 * screenH, dur.toLong()
                    )
                }
                2 -> {
                    val action = input.readInt()
                    TouchAccessibilityService.instance?.global(action)
                }
            }
        }
    }

    private fun closeClient() {
        output = null
        try {
            clientSocket?.close()
        } catch (e: Exception) {
        }
        clientSocket = null
    }

    override fun onDestroy() {
        running = false
        closeClient()
        try {
            serverSocket?.close()
        } catch (e: Exception) {
        }
        virtualDisplay?.release()
        imageReader?.close()
        projection?.stop()
        captureThread?.quitSafely()
        super.onDestroy()
    }
}
