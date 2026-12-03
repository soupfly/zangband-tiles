package com.zangtiles

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast
import java.io.File

class MainActivity : Activity(), Game.Listener {

    private lateinit var gameView: GameView
    private lateinit var bar: LinearLayout
    private val ui = Handler(Looper.getMainLooper())
    private var barKey = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val libDir = AssetInstaller.install(this)
        Sfx.init(applicationContext)

        gameView = GameView(this)
        bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.rgb(20, 20, 24))
            gravity = Gravity.CENTER
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            addView(gameView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)))
        }
        setContentView(root)

        gameView.isFocusable = true
        gameView.isFocusableInTouchMode = true
        gameView.defaultFocusHighlightEnabled = false
        gameView.requestFocus()
        gameView.onStateChanged = { updateBar() }
        Game.listener = this
        Game.start(File(libDir).absolutePath)
        updateBar()
    }

    override fun onPause() {
        super.onPause()
        if (Game.started) Game.nativeSave()
    }

    override fun onDestroy() {
        if (Game.listener === this) Game.listener = null
        super.onDestroy()
    }

    // ---- Game.Listener (called on the game thread) ----

    override fun onFrame() {
        gameView.frameReady()
    }

    override fun onText(kind: Int, text: String) {
        if (kind == 2 || text.isBlank()) return
        ui.post { Toast.makeText(this, text, Toast.LENGTH_SHORT).show() }
    }

    override fun onQuit(text: String) {
        ui.post {
            AlertDialog.Builder(this)
                .setTitle("Zangband")
                .setMessage(if (text.isBlank()) "The game has ended." else text)
                .setCancelable(false)
                .setPositiveButton("Close") { _, _ ->
                    finishAndRemoveTask()
                    android.os.Process.killProcess(android.os.Process.myPid())
                }
                .show()
        }
    }

    // ---- Action bar ----

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private data class Act(val label: String, val run: () -> Unit)

    private fun keys(s: String): () -> Unit = { Game.keys(s) }

    /** Rebuild the bottom buttons when the game's situation changes. */
    fun updateBar() {
        val s = gameView.state
        val acts = mutableListOf<Act>()
        when {
            s.yesNo -> {
                acts += Act("Yes", keys("y"))
                acts += Act("No", keys("n"))
                acts += Act("Esc") { Game.nativeKey(Game.ESC) }
            }
            s.more -> {
                acts += Act("Continue", keys(" "))
                acts += Act("Skip all") { Game.nativeKey(Game.ESC) }
            }
            s.direction -> {
                acts += Act("Nearest", keys("'"))
                acts += Act("Target", keys("*"))
                acts += Act("Cancel") { Game.nativeKey(Game.ESC) }
            }
            s.shop && !s.prompt -> {
                acts += Act("Buy", keys("p"))
                acts += Act("Sell", keys("s"))
                acts += Act("Examine", keys("x"))
                acts += Act("Next page", keys(" "))
                acts += Act("Leave") { Game.nativeKey(Game.ESC) }
            }
            s.mapMode && s.command -> {
                acts += Act("Items") { gameView.inventoryMode = true; Game.keys("i") }
                acts += Act("Cast", keys("m"))
                acts += Act("Rest", keys("R&\r"))
                acts += smartAction(s)
                acts += Act("Map", keys("M"))
                acts += Act("More") { showMoreMenu() }
            }
            else -> {
                acts += Act("Esc") { Game.nativeKey(Game.ESC) }
                acts += Act("Enter") { Game.nativeKey(Game.ENTER) }
                acts += Act("Space", keys(" "))
                acts += Act("Keys") { gameView.showKeyboard() }
            }
        }

        val key = acts.joinToString("|") { it.label }
        if (key == barKey) return
        barKey = key
        bar.removeAllViews()
        for (a in acts) {
            val b = Button(this).apply {
                text = a.label
                isAllCaps = false
                textSize = 13f
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.rgb(45, 45, 55))
                setPadding(0, 0, 0, 0)
                isFocusable = false
                setOnClickListener { a.run() }
            }
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            lp.setMargins(dp(2), dp(4), dp(2), dp(4))
            bar.addView(b, lp)
        }
    }

    /** The button that changes with where you stand. */
    private fun smartAction(s: GameView.State): Act = when {
        s.under == 1 -> Act("Go down", keys(">"))
        s.under == 2 -> Act("Go up", keys("<"))
        s.under == 3 -> Act("Enter") { enterBuilding() }
        s.objectHere -> Act("Pick up", keys(",")) // "g" skips picking up while always_pickup is on
        s.doors > 0 -> Act("Open", keys("o"))
        else -> Act("Search", keys("s"))
    }

    private val moreCommands = listOf(
        "Equipment" to "e", "Look around" to "l", "Character sheet" to "C",
        "Drink a potion" to "q", "Read a scroll" to "r", "Eat" to "E",
        "Wield / wear" to "w", "Take off" to "t", "Drop" to "d",
        "Fire missile" to "f", "Throw" to "v", "Aim a wand" to "a",
        "Use a staff" to "u", "Zap a rod" to "z", "Activate" to "A",
        "Browse spells" to "b", "Study (learn a spell)" to "G", "Fuel light" to "F",
        "Close a door" to "c", "Tunnel" to "T", "Disarm a trap" to "D",
        "Message history" to "\u0010", "Options" to "=", "Help" to "?",
        "Save game" to "\u0013", "Keyboard" to "",
    )

    private fun showMoreMenu() {
        val labels = moreCommands.map { it.first } + (if (Sfx.enabled) "Sound: on (tap to mute)" else "Sound: off (tap to turn on)")
        AlertDialog.Builder(this)
            .setItems(labels.toTypedArray()) { _, i ->
                if (i == moreCommands.size) {
                    Sfx.setEnabled(!Sfx.enabled)
                    Toast.makeText(this, if (Sfx.enabled) "Sound on" else "Sound off", Toast.LENGTH_SHORT).show()
                    return@setItems
                }
                val k = moreCommands[i].second
                if (k.isEmpty()) gameView.showKeyboard() else Game.keys(k)
            }
            .show()
    }

    /**
     * Zangband enters a shop when you walk onto its door, so standing on one
     * (after loading a save, or leaving) needs a step off and back on.
     */
    private fun enterBuilding() {
        val c = gameView.openNeighbour() ?: return
        Game.keys(";" + c + ";" + GameView.opposite(c))
    }

    /** Tapping yourself on the map. */
    fun showSelfMenu() {
        val s = gameView.state
        val items = mutableListOf<Pair<String, String>>()
        if (s.under == 1) items += "Go down the stairs" to ">"
        if (s.under == 2) items += "Go up the stairs" to "<"
        if (s.under == 3) items += "Enter the building" to "ENTER"
        if (s.objectHere) items += "Pick up" to ","
        items += "Rest until done" to "R&\r"
        items += "Search" to "s"
        items += "Look around" to "l"
        items += "Inventory" to "i"
        items += "Character sheet" to "C"
        AlertDialog.Builder(this)
            .setItems(items.map { it.first }.toTypedArray()) { _, i ->
                if (items[i].second == "i") gameView.inventoryMode = true
                if (items[i].second == "ENTER") enterBuilding() else Game.keys(items[i].second)
            }
            .show()
    }

    /** Tapping an item for sale. */
    fun showShopItemMenu(letter: Char, line: String) {
        val body = line.trim().replace(Regex("^[a-zA-Z0-9]\\)\\s*"), "")
        val name = body.replace(Regex("\\s{2,}.*$"), "")
        val price = Regex("(\\d+)\\s*$").find(body)?.groupValues?.get(1)
        AlertDialog.Builder(this)
            .setTitle(name)
            .setItems(arrayOf(if (price != null) "Buy ($price gold)" else "Buy", "Examine")) { _, i ->
                Game.keys((if (i == 0) "p" else "x") + letter)
            }
            .setNegativeButton("Back", null)
            .show()
    }

    private val allItemActions = listOf(
        "Wield / wear" to "w", "Take off" to "t", "Drink" to "q", "Read" to "r", "Eat" to "E",
        "Use staff" to "u", "Aim wand" to "a", "Zap rod" to "z", "Activate" to "A",
        "Fuel light" to "F", "Fire" to "f", "Throw" to "v", "Inspect" to "I", "Drop" to "d",
    )

    /** The likely actions for an item, guessed from its name, then the rest. */
    private fun itemActionsFor(name: String): List<Pair<String, String>> {
        val n = name.lowercase()
        val first = mutableListOf<String>()
        when {
            "potion" in n -> first += "q"
            "scroll" in n -> first += "r"
            "ration" in n || "food" in n || "mushroom" in n || "biscuit" in n || "jerky" in n ||
                "waybread" in n || "slime mold" in n || "apple" in n || "beer" in n || "wine" in n -> first += "E"
            "staff" in n && "staff of" in n -> first += "u"
            "wand" in n -> first += "a"
            "rod " in n || n.endsWith("rod") -> first += "z"
            "flask" in n -> { first += "F"; first += "v" }
            "torch" in n || "lantern" in n -> { first += "w"; first += "F" }
            "shot" in n || "pebble" in n || "arrow" in n || "bolt" in n -> first += "f"
            "spellbook" in n || "book" in n -> first += "b"
            else -> first += "w"
        }
        val byKey = allItemActions.associate { it.second to it.first } + ("b" to "Browse")
        val head = first.map { byKey[it]!! to it }
        val common = listOf("I", "v", "d").filter { it !in first }.map { byKey[it]!! to it }
        val rest = allItemActions.filter { it.second !in first && it.second !in listOf("I", "v", "d") }
        return head + common + rest
    }

    /** Tapping an item in the inventory list. */
    fun showItemMenu(letter: Char, line: String, all: Boolean = false) {
        val name = line.trim().replace(Regex("^[a-zA-Z0-9]\\)\\s*"), "").replace(Regex("\\s{2,}.*$"), "")
        val full = itemActionsFor(name)
        // The likely actions plus Inspect/Throw/Drop, then everything else on request
        val short = full.take(full.indexOfFirst { it.second == "d" } + 1)
        val acts = if (all) full else short + ("More actions\u2026" to "")
        AlertDialog.Builder(this)
            .setTitle(name)
            .setItems(acts.map { it.first }.toTypedArray()) { _, i ->
                val k = acts[i].second
                if (k.isEmpty()) { showItemMenu(letter, line, true); return@setItems }
                gameView.inventoryMode = false
                Game.nativeKey(Game.ESC)
                Game.keys(k + letter)
            }
            .setNegativeButton("Back", null)
            .show()
    }
}

/** Copies the game's data files out of the APK the first time (and after updates). */
object AssetInstaller {
    // Re-copy the game files whenever the app is updated (tile mapping, help files...)
    private fun version(act: Activity) =
        "3-" + act.packageManager.getPackageInfo(act.packageName, 0).longVersionCode

    // Folders the game writes to. They're empty in the APK, so the packer leaves them out.
    private val WRITABLE = listOf("apex", "bone", "data", "info", "save", "user")

    fun install(act: Activity): String {
        val lib = File(act.filesDir, "lib")
        for (d in WRITABLE) File(lib, d).mkdirs()
        val marker = File(lib, ".installed")
        val version = version(act)
        if (marker.exists() && marker.readText().trim() == version) return lib.path

        copyDir(act, "lib", lib)
        // Compiled data is rebuilt from lib/edit by the game when missing
        File(lib, "data").listFiles()?.forEach { if (it.name.endsWith(".raw")) it.delete() }
        marker.writeText(version)
        return lib.path
    }

    private fun copyDir(act: Activity, asset: String, dest: File) {
        val children = act.assets.list(asset) ?: emptyArray()
        if (children.isEmpty()) {
            // A file. Never overwrite the player's save or their own files.
            if (dest.parentFile?.name == "save" || dest.parentFile?.name == "user") {
                if (dest.exists()) return
            }
            dest.parentFile?.mkdirs()
            act.assets.open(asset).use { input -> dest.outputStream().use { input.copyTo(it) } }
            return
        }
        dest.mkdirs()
        for (c in children) copyDir(act, "$asset/$c", File(dest, c))
    }
}
