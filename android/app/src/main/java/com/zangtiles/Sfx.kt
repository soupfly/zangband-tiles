package com.zangtiles

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.SystemClock

/**
 * Chiptune sound effects. Files are assets/sfx/<id>-<name>.wav, where id is
 * the game's SOUND_* number (made by tools/make_sfx.py).
 */
object Sfx {
    private var pool: SoundPool? = null
    private val ids = HashMap<Int, Int>()          // game sound -> SoundPool id
    private val lastPlayed = HashMap<Int, Long>()
    private var lastAny = 0L
    @Volatile var enabled = true
        private set
    private var prefs: android.content.SharedPreferences? = null

    fun init(ctx: Context) {
        if (pool != null) return
        prefs = ctx.getSharedPreferences("view", Context.MODE_PRIVATE)
        enabled = prefs!!.getBoolean("sound", true)
        val p = SoundPool.Builder()
            .setMaxStreams(6)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .build()
        val am = ctx.assets
        for (f in am.list("sfx") ?: emptyArray()) {
            val id = f.substringBefore('-').toIntOrNull() ?: continue
            am.openFd("sfx/$f").use { fd -> ids[id] = p.load(fd, 1) }
        }
        pool = p
    }

    fun setEnabled(on: Boolean) {
        enabled = on
        prefs?.edit()?.putBoolean("sound", on)?.apply()
    }

    /** Called on the game thread. Skips repeats that come too fast to hear. */
    @Synchronized fun play(sound: Int) {
        if (!enabled) return
        val p = pool ?: return
        val sid = ids[sound] ?: return
        val now = SystemClock.uptimeMillis()
        if (now - (lastPlayed[sound] ?: 0L) < 70) return
        if (now - lastAny < 25) return
        lastPlayed[sound] = now
        lastAny = now
        p.play(sid, 0.7f, 0.7f, 1, 0, 1f)
    }
}
