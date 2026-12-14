package it.dal.heyjarvis

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.Log

object ClaudeLauncher {
    const val PKG = "com.anthropic.claude"

    /**
     * Intent per aprire Claude: prima prova la modalità assistente (che su Claude
     * avvia la conversazione vocale), poi il comando vocale, infine l'app normale.
     */
    fun intent(c: Context): Intent? {
        val pm = c.packageManager
        val candidates = listOf(
            Intent(Intent.ACTION_ASSIST).setPackage(PKG),
            Intent(Intent.ACTION_VOICE_COMMAND).setPackage(PKG),
        )
        for (i in candidates) {
            if (i.resolveActivity(pm) != null) return i.addFlags(FLAGS)
        }
        return pm.getLaunchIntentForPackage(PKG)?.addFlags(FLAGS)
    }

    private const val FLAGS = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED

    fun isInstalled(c: Context): Boolean = intent(c) != null

    /** true se è riuscito ad aprire Claude direttamente. */
    fun launch(c: Context): Boolean {
        val i = intent(c) ?: return false
        // Da background Android permette di aprire app solo con "Mostra sopra altre app"
        if (!Settings.canDrawOverlays(c) && c !is android.app.Activity) return false
        return try {
            c.startActivity(i); true
        } catch (e: Exception) {
            Log.e("HeyJarvis", "Apertura Claude fallita", e); false
        }
    }
}
