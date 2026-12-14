package it.dal.heyjarvis

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView

class MainActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var toggle: Button
    private lateinit var meter: ProgressBar
    private lateinit var meterLabel: TextView
    private lateinit var checks: TextView
    private val ui = Handler(Looper.getMainLooper())
    private var peak = 0f

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            ui.postDelayed(this, 150)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), px(28), px(20), px(28))
            setBackgroundColor(Color.parseColor("#0B1220"))
        }

        root.addView(TextView(this).apply {
            text = "HEY JARVIS"
            textSize = 28f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.parseColor("#5CC8FF"))
            letterSpacing = 0.15f
        })
        status = TextView(this).apply {
            textSize = 16f
            setTextColor(Color.WHITE)
            setPadding(0, px(8), 0, px(16))
        }
        root.addView(status)

        toggle = Button(this).apply {
            textSize = 18f
            setOnClickListener { onToggle() }
        }
        root.addView(toggle)

        meterLabel = TextView(this).apply {
            setTextColor(Color.parseColor("#9FB3C8"))
            setPadding(0, px(18), 0, px(4))
        }
        root.addView(meterLabel)
        meter = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        root.addView(meter)

        // Sensibilità
        val sensLabel = TextView(this).apply {
            setTextColor(Color.parseColor("#9FB3C8"))
            setPadding(0, px(20), 0, px(4))
        }
        root.addView(sensLabel)
        val sens = SeekBar(this).apply {
            max = 60 // soglia 0.20 .. 0.80
            progress = ((Prefs.threshold(this@MainActivity) - 0.2f) * 100).toInt().coerceIn(0, 60)
        }
        fun sensText() {
            val t = Prefs.threshold(this)
            sensLabel.text = "Soglia di attivazione: %.2f  (più bassa = più sensibile)".format(t)
        }
        sensText()
        sens.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                Prefs.setThreshold(this@MainActivity, 0.2f + p / 100f); sensText()
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        root.addView(sens)

        // Pausa dopo l'attivazione
        val pauseLabel = TextView(this).apply {
            setTextColor(Color.parseColor("#9FB3C8"))
            setPadding(0, px(16), 0, px(4))
        }
        root.addView(pauseLabel)
        val pause = SeekBar(this).apply {
            max = 17 // 15 .. 300 secondi, passi da 15
            progress = (Prefs.pauseSeconds(this@MainActivity) / 15 - 1).coerceIn(0, 17)
        }
        fun pauseText() {
            pauseLabel.text = "Dopo \"Hey Jarvis\" lascio il microfono a Claude per ${Prefs.pauseSeconds(this)} s"
        }
        pauseText()
        pause.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                Prefs.setPauseSeconds(this@MainActivity, (p + 1) * 15); pauseText()
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        root.addView(pause)

        // Controlli e permessi
        root.addView(TextView(this).apply {
            text = "IMPOSTAZIONI DEL TELEFONO"
            setTextColor(Color.parseColor("#5CC8FF"))
            setPadding(0, px(24), 0, px(6))
        })
        checks = TextView(this).apply {
            setTextColor(Color.WHITE)
            setLineSpacing(0f, 1.3f)
        }
        root.addView(checks)

        root.addView(Button(this).apply {
            text = "1. Consenti \"Mostra sopra altre app\""
            setOnClickListener {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                )
            }
        })
        root.addView(Button(this).apply {
            text = "2. Togli il risparmio batteria"
            setOnClickListener { askBatteryExemption() }
        })
        root.addView(Button(this).apply {
            text = "3. Impostazioni app (avvio automatico)"
            setOnClickListener {
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                )
            }
        })
        root.addView(Button(this).apply {
            text = "Prova: apri Claude adesso"
            setOnClickListener { ClaudeLauncher.launch(this@MainActivity) }
        })

        root.addView(TextView(this).apply {
            text = "Suggerimento: nella schermata delle app recenti tieni premuta Hey Jarvis e scegli " +
                "\"Blocca\", così Realme non la chiude."
            setTextColor(Color.parseColor("#9FB3C8"))
            setPadding(0, px(16), 0, 0)
            gravity = Gravity.START
        })

        setContentView(ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0B1220"))
            addView(root)
        })

        askRuntimePermissions()
    }

    override fun onResume() {
        super.onResume()
        // Se l'ascolto era acceso e il sistema l'ha chiuso, riaccendilo
        if (Prefs.wantListening(this) && !WakeWordService.running && hasMic()) {
            WakeWordService.start(this)
        }
        ui.post(tick)
    }

    override fun onPause() {
        super.onPause()
        ui.removeCallbacks(tick)
    }

    private fun hasMic() =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun askRuntimePermissions() {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
        val missing = perms.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 7)
    }

    private fun askBatteryExemption() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        } else {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            )
        }
    }

    private fun onToggle() {
        if (WakeWordService.running) {
            Prefs.setWantListening(this, false)
            WakeWordService.stop(this)
        } else {
            if (!hasMic()) { askRuntimePermissions(); return }
            Prefs.setWantListening(this, true)
            WakeWordService.start(this)
        }
        ui.postDelayed({ refresh() }, 300)
    }

    private fun refresh() {
        val on = WakeWordService.running
        val err = WakeWordService.lastError
        status.text = when {
            err != null -> "Problema: $err"
            on -> "In ascolto. Di' \"Hey Jarvis\"."
            else -> "Spento."
        }
        toggle.text = if (on) "Ferma ascolto" else "Avvia ascolto"

        val s = if (on) WakeWordService.lastScore else 0f
        peak = maxOf(s, peak * 0.97f)
        meter.progress = (s * 100).toInt()
        meterLabel.text = "Livello riconoscimento: %d%%   (picco %d%%)".format((s * 100).toInt(), (peak * 100).toInt())

        val pm = getSystemService(PowerManager::class.java)
        fun mark(ok: Boolean) = if (ok) "✅" else "❌"
        checks.text = buildString {
            appendLine("${mark(hasMic())} Microfono")
            appendLine("${mark(Settings.canDrawOverlays(this@MainActivity))} Mostra sopra altre app (serve per aprire Claude)")
            appendLine("${mark(pm.isIgnoringBatteryOptimizations(packageName))} Nessun limite batteria")
            append("${mark(ClaudeLauncher.isInstalled(this@MainActivity))} App Claude installata")
        }
    }
}
