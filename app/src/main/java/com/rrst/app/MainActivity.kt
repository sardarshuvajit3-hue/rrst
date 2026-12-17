package com.rrst.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections

class MainActivity : Activity() {

    private val reqCapture = 100
    private val reqNotif = 101
    private lateinit var statusView: TextView
    private lateinit var ipInput: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(pad, pad, pad, pad)

        val title = TextView(this)
        title.text = "rrst"
        title.textSize = 28f
        root.addView(title)

        statusView = TextView(this)
        statusView.textSize = 16f
        statusView.setPadding(0, pad, 0, pad)
        root.addView(statusView)

        root.addView(heading("Phone that is shared and controlled"))
        root.addView(button("1. Open accessibility settings") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        root.addView(button("2. Start sharing my screen") { startCapture() })
        root.addView(button("Stop sharing") {
            startService(Intent(this, ShareService::class.java).setAction("STOP"))
        })

        root.addView(heading("Phone that views and controls"))
        ipInput = EditText(this)
        ipInput.hint = "IP address of the other phone"
        ipInput.inputType = InputType.TYPE_CLASS_TEXT
        root.addView(ipInput)
        root.addView(button("Connect") { connect() })

        val scroll = ScrollView(this)
        scroll.addView(root)
        setContentView(scroll)

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), reqNotif)
        }
    }

    override fun onResume() {
        super.onResume()
        val touch = if (TouchAccessibilityService.instance != null) "ON" else "OFF"
        statusView.text = "My IP: " + localIp() + "\nTouch control (accessibility): " + touch
    }

    private fun heading(text: String): TextView {
        val t = TextView(this)
        t.text = text
        t.textSize = 18f
        t.setPadding(0, 32, 0, 8)
        return t
    }

    private fun button(text: String, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = text
        b.setOnClickListener { onClick() }
        return b
    }

    private fun startCapture() {
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(mpm.createScreenCaptureIntent(), reqCapture)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == reqCapture && resultCode == RESULT_OK && data != null) {
            val i = Intent(this, ShareService::class.java)
            i.putExtra("code", resultCode)
            i.putExtra("data", data)
            startForegroundService(i)
            Toast.makeText(this, "Sharing started. Other phone can connect now.", Toast.LENGTH_LONG).show()
        }
    }

    private fun connect() {
        val host = ipInput.text.toString().trim()
        if (host.isEmpty()) {
            Toast.makeText(this, "Enter the IP address first", Toast.LENGTH_SHORT).show()
            return
        }
        val i = Intent(this, ViewerActivity::class.java)
        i.putExtra("host", host)
        startActivity(i)
    }

    private fun localIp(): String {
        var fallback = "unknown"
        try {
            val list = NetworkInterface.getNetworkInterfaces() ?: return fallback
            for (ni in Collections.list(list)) {
                for (addr in Collections.list(ni.inetAddresses)) {
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        val ip = addr.hostAddress ?: continue
                        if (ni.name.startsWith("wlan") || ni.name.startsWith("ap")) return ip
                        fallback = ip
                    }
                }
            }
        } catch (e: Exception) {
        }
        return fallback
    }
}
