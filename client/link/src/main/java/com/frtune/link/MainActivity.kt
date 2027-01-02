package com.frtune.link

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Pantalla única: escribe el host/puerto del anfitrión FrTune (por defecto 192.168.49.1:8181) y
 * conecta el túnel. Sin Compose ni dependencias extra, para que el APK sea mínimo.
 */
class MainActivity : Activity() {
    private lateinit var host: EditText
    private lateinit var port: EditText
    private lateinit var btn: Button
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) {
            runCatching { requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 9) }
        }
        val pad = (resources.displayMetrics.density * 20).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        fun label(t: String) = TextView(this).apply { text = t; setPadding(0, pad / 2, 0, 4) }

        root.addView(TextView(this).apply {
            text = "FrTune Conectar"
            textSize = 22f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, pad / 2)
        })
        root.addView(TextView(this).apply {
            text = "1) Únete por Wi‑Fi a la red del anfitrión (DIRECT‑GO‑FrTune).\n2) Deja 192.168.49.1 y 8181.\n3) Conectar y acepta el aviso de VPN. Todo el tráfico saldrá por el anfitrión."
        })

        root.addView(label("Host del anfitrión"))
        host = EditText(this).apply { setText("192.168.49.1"); inputType = InputType.TYPE_CLASS_TEXT }
        root.addView(host)

        root.addView(label("Puerto SOCKS"))
        port = EditText(this).apply { setText("8181"); inputType = InputType.TYPE_CLASS_NUMBER }
        root.addView(port)

        btn = Button(this).apply {
            setPadding(0, pad / 2, 0, pad / 2)
            setOnClickListener { if (LinkVpn.running) LinkVpn.stop(this@MainActivity).also { refresh() } else connect() }
        }
        root.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = pad })

        status = TextView(this).apply { setPadding(0, pad / 2, 0, 0) }
        root.addView(status)

        setContentView(root)
        refresh()
    }

    private fun connect() {
        LinkVpn.proxyHost = host.text.toString().trim().ifBlank { "192.168.49.1" }
        LinkVpn.proxyPort = port.text.toString().trim().toIntOrNull() ?: 8181
        val prep = runCatching { VpnService.prepare(this) }.getOrNull()
        if (prep != null) startActivityForResult(prep, 1) else startTunnel()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1 && resultCode == Activity.RESULT_OK) startTunnel()
        else status.text = "Permiso de VPN no concedido."
    }

    private fun startTunnel() {
        runCatching { startForegroundService(Intent(this, LinkVpn::class.java)) }
        status.postDelayed({ refresh() }, 800)
    }

    override fun onResume() {
        super.onResume()
        // Auto-conectar si ya se autorizó la VPN antes (como NetShare: abrir y andar).
        if (!LinkVpn.running && runCatching { VpnService.prepare(this) }.getOrNull() == null) startTunnel()
        refresh()
    }

    private fun refresh() {
        val on = LinkVpn.running
        btn.text = if (on) "Desconectar" else "Conectar (recibir internet)"
        status.text = if (on) "Conectado: el tráfico sale por ${LinkVpn.proxyHost}:${LinkVpn.proxyPort}." else "Desconectado."
        status.setTextColor(if (on) Color.parseColor("#2E7D32") else Color.DKGRAY)
    }
}
