package it.dal.heyjarvis

import android.content.Context

object Prefs {
    private const val FILE = "jarvis"

    private fun sp(c: Context) = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** Soglia di attivazione 0..1: più bassa = più sensibile (più falsi allarmi). */
    fun threshold(c: Context): Float = sp(c).getFloat("threshold", 0.5f)
    fun setThreshold(c: Context, v: Float) = sp(c).edit().putFloat("threshold", v).apply()

    /** Secondi in cui lascia il microfono a Claude dopo l'attivazione. */
    fun pauseSeconds(c: Context): Int = sp(c).getInt("pause", 60)
    fun setPauseSeconds(c: Context, v: Int) = sp(c).edit().putInt("pause", v).apply()

    fun wantListening(c: Context): Boolean = sp(c).getBoolean("want", false)
    fun setWantListening(c: Context, v: Boolean) = sp(c).edit().putBoolean("want", v).apply()
}
