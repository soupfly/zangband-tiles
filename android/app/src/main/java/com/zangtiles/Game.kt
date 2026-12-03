package com.zangtiles

/**
 * Bridge to the Zangband C code (main-android.c).
 *
 * The game runs on its own thread inside nativeRun(). It calls back into
 * the static methods below; [listener] forwards those to the UI.
 */
object Game {
    const val W = 80
    const val H = 24
    const val CTX_SIZE = 13

    // Context slots filled by the C side (see fill_context in main-android.c)
    const val CTX_PX = 0          // player's column on screen (-1 = no map)
    const val CTX_PY = 1          // player's row on screen
    const val CTX_UNDER = 2       // 1 = down stairs, 2 = up stairs
    const val CTX_OBJECT = 3      // 1 = something to pick up
    const val CTX_DOORS = 4       // closed doors next to the player
    const val CTX_CMD = 5         // 1 = game is waiting for a command
    const val CTX_DEPTH = 6
    const val CTX_HP = 7
    const val CTX_MHP = 8
    const val CTX_ICKY = 9        // 1 = a full-screen menu is open
    const val CTX_CX = 10         // cursor
    const val CTX_CY = 11
    const val CTX_FREEDIR = 12    // direction key toward an empty square next to the player

    interface Listener {
        fun onFrame()
        fun onText(kind: Int, text: String)
        fun onQuit(text: String)
    }

    @Volatile var listener: Listener? = null
    @Volatile var started = false

    init {
        System.loadLibrary("zangband")
    }

    fun start(libPath: String) {
        if (started) return
        started = true
        // Big stack: the game recurses in places (Lua, map generation)
        Thread(null, { nativeRun(libPath) }, "zangband", 16L * 1024 * 1024).start()
    }

    // ---- called from C on the game thread ----
    @JvmStatic fun onFrame() { listener?.onFrame() }
    @JvmStatic fun onText(kind: Int, text: String) {
        android.util.Log.i("zangband", "text[$kind]: $text")
        listener?.onText(kind, text)
    }
    @JvmStatic fun onQuit(text: String) { listener?.onQuit(text) }
    @JvmStatic fun onSound(id: Int) { Sfx.play(id) }

    // ---- into C ----
    @JvmStatic external fun nativeRun(libPath: String)
    @JvmStatic external fun nativeKey(key: Int)
    @JvmStatic external fun nativeTap(x: Int, y: Int)
    @JvmStatic external fun nativeLook(x: Int, y: Int)
    @JvmStatic external fun nativeSave()
    @JvmStatic external fun nativeStopTravel()
    @JvmStatic external fun nativeFrame(out: ByteArray, ctx: IntArray): Int

    fun keys(s: String) { for (ch in s) nativeKey(ch.code) }

    const val ESC = 27
    const val ENTER = 13
    const val BACKSPACE = 8
}
