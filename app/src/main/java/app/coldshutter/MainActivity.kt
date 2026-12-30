package app.coldshutter

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.text.format.DateUtils
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedDispatcher
import app.coldshutter.core.*
import app.coldshutter.device.*
import app.coldshutter.ui.*
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/** Everything that exists only while the vault is open. */
private class Session(val vault: Vault, val tripwire: Tripwire, val storageBefore: StorageSnapshot?) {
    val loading = HashSet<String>()
    val thumbs = object : LinkedHashMap<String, Bitmap>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>): Boolean {
            val full = size > 90
            if (full) eldest.value.blank()
            return full
        }
    }

    fun close() {
        tripwire.close()
        vault.close()
        thumbs.values.forEach { it.blank() }
        thumbs.clear()
    }
}

/**
 * The whole app is this one window. It is covered the moment it isn't in front, and the vault locks the moment
 * it isn't visible, so there is never an open vault behind another app.
 */
class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())

    /** Anything that changes the vault. Locking waits for this to finish. */
    private val work = Executors.newSingleThreadExecutor()

    /** Opening photos and thumbnails. Locking doesn't wait for these. */
    private val reads = Executors.newSingleThreadExecutor()
    private val chip by lazy { AndroidChipKeys() }
    private val radios by lazy { Radios(this) }
    private val storage by lazy { StorageWatch(this) }
    private val folder by lazy { File(noBackupFilesDir, "vault") }

    private lateinit var page: FrameLayout
    private lateinit var line: OpenLine
    private lateinit var cover: View

    @Volatile private var session: Session? = null
    private var visible = false
    private var lastTouch = 0L

    // The current screen: what Back does, what to refresh twice a second, and how to clean up. Cleaning up is told
    // whether the vault is locking right now.
    private var onBack: (() -> Unit)? = null
    private var onTick: (() -> Unit)? = null
    private var onLeave: ((locking: Boolean) -> Unit)? = null
    private var keepWhenHidden = false
    private var afterPermission: (() -> Unit)? = null

    private val tick = object : Runnable {
        override fun run() {
            onTick?.invoke()
            session?.let { open ->
                open.tripwire.check()
                val left = 1f - (SystemClock.elapsedRealtime() - lastTouch).toFloat() / LOCK_AFTER
                if (session != null) if (left <= 0) lock("Locked after two minutes without a touch") else line.left = left
            }
            main.postDelayed(this, 500)
        }
    }

    // ---- The window ----------------------------------------------------------------------------------------

    override fun onCreate(saved: Bundle?) {
        super.onCreate(null) // never bring anything back from before
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        window.setHideOverlayWindows(true)
        setRecentsScreenshotEnabled(false)
        stayQuietIfWeCrash()

        page = FrameLayout(this)
        line = OpenLine(this)
        cover = View(this).apply { setBackgroundColor(Ink.DEEP); isClickable = true }
        val root = FrameLayout(this).apply {
            setBackgroundColor(Ink.DEEP)
            filterTouchesWhenObscured = true
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
            // Real accessibility tools still work. Other apps that use accessibility to read the screen don't.
            setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
            addView(page, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { topMargin = dp(4) })
            addView(line, FrameLayout.LayoutParams(MATCH_PARENT, dp(4)))
            addView(cover, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            setOnApplyWindowInsetsListener { view, insets ->
                val edge = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(edge.left, edge.top, edge.right, edge.bottom)
                WindowInsets.CONSUMED
            }
        }
        setContentView(root)
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
            onBack?.invoke() ?: finishAndRemoveTask()
        }
        showChecks()
    }

    /** A crash report could carry pieces of memory to Google. Debug builds still crash normally so bugs can be found. */
    private fun stayQuietIfWeCrash() {
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) return
        Thread.setDefaultUncaughtExceptionHandler { _, _ -> Process.killProcess(Process.myPid()) }
    }

    @SuppressLint("MissingSuperCall") // Saved state goes to another process. Nothing on these screens may.
    override fun onSaveInstanceState(state: Bundle) = Unit

    override fun onWindowFocusChanged(focused: Boolean) {
        super.onWindowFocusChanged(focused)
        cover.visibility = if (focused) View.GONE else View.VISIBLE
    }

    override fun onStart() {
        super.onStart()
        visible = true
        main.post(tick)
    }

    override fun onStop() {
        super.onStop()
        visible = false
        main.removeCallbacks(tick)
        lock()
        if (!keepWhenHidden) showChecks()
    }

    override fun onDestroy() {
        super.onDestroy()
        work.shutdown()
        reads.shutdown()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        lastTouch = SystemClock.elapsedRealtime()
        return super.dispatchTouchEvent(event)
    }

    private fun show(
        view: View, back: (() -> Unit)?, tick: (() -> Unit)? = null, keep: Boolean = false, leave: ((Boolean) -> Unit)? = null,
    ) {
        val cleanUp = onLeave
        onLeave = null
        cleanUp?.invoke(false)
        page.removeAllViews()
        page.addView(view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        onBack = back
        onTick = tick
        keepWhenHidden = keep
        onLeave = leave
        tick?.invoke()
    }

    /**
     * Runs [job] off the main thread, then [then] back on it. If the vault has locked meanwhile, the result goes
     * to [tooLate] instead, to be wiped.
     */
    private fun <T> background(
        open: Session, job: (Vault) -> T, failed: (String) -> Unit = {}, tooLate: (T) -> Unit = {}, on: Executor = work, then: (T) -> Unit,
    ) {
        on.execute {
            val result = runCatching { job(open.vault) }
            main.post {
                if (session !== open) result.onSuccess(tooLate)
                else result.fold(then) { failed((it as? VaultProblem)?.message ?: "That didn't work. Try again.") }
            }
        }
    }

    // ---- Locking and unlocking -----------------------------------------------------------------------------

    private fun begin(vault: Vault, before: StorageSnapshot?) {
        if (!visible || radios.problem() != null) {
            vault.close()
            return showChecks(radios.problem())
        }
        if (NetworkBlock.permissionRequest(this) == null) NetworkBlock.start(this)
        lastTouch = SystemClock.elapsedRealtime()
        session = Session(vault, Tripwire(this, radios) { why -> main.post { lock(why) } }, before)
        showVault(Kind.PHOTO)
    }

    private fun lock(why: String? = null) {
        val open = session ?: return
        cover.visibility = View.VISIBLE
        val cleanUp = onLeave
        onLeave = null
        cleanUp?.invoke(true)
        // Let a photo that is being encrypted finish, or it would be lost.
        runCatching { work.submit {}.get(3, TimeUnit.SECONDS) }
        session = null
        open.close()
        NetworkBlock.stop()
        line.left = null
        showChecks(why)
        cover.visibility = if (hasWindowFocus()) View.GONE else View.VISIBLE
    }

    // ---- Before opening ------------------------------------------------------------------------------------

    private fun showChecks(notice: String? = null) {
        fun settings(action: String) = startActivity(Intent(action))
        val message = text(notice.orEmpty(), 16f, Ink.ALARM).apply { visibility = if (notice == null) View.GONE else View.VISIBLE; setPadding(0, dp(8), 0, dp(8)) }
        fun say(words: String) { message.text = words; message.visibility = View.VISIBLE }

        val airplane = Row(this, false, "Airplane mode", "") { settings(Settings.ACTION_AIRPLANE_MODE_SETTINGS) }
        val wifi = Row(this, false, "Wi-Fi", "") { settings(Settings.ACTION_WIFI_SETTINGS) }
        val bluetooth = Row(this, false, "Bluetooth", "") { settings(Settings.ACTION_BLUETOOTH_SETTINGS) }
        val restart = Row(this, false, "Fresh restart", "")
        val cable = Row(this, false, "No computer attached", "")
        val debugging = Row(this, false, "USB debugging", "") { settings(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS) }
        val screenLock = Row(this, false, "Screen lock", "") { settings(Settings.ACTION_SECURITY_SETTINGS) }
        val watching = Row(this, false, "Storage watch", "") { settings(Settings.ACTION_USAGE_ACCESS_SETTINGS) }
        val blocking = Row(this, false, "Network block", "") {
            if (radios.problem() != null) say("Turn the radios off first.")
            else NetworkBlock.permissionRequest(this)?.let { startActivityForResult(it, ASK_BLOCK) }
        }
        var blockReady: Boolean? = null

        fun freshRestart() = (radios.bytesSinceRestart() ?: Long.MAX_VALUE) <= Radios.NOTHING_MUCH
        fun missing() = radios.problem() ?: if (freshRestart()) null else "Restart the phone first, with airplane mode on"

        fun refresh() {
            airplane.update(radios.airplaneMode, if (radios.airplaneMode) "On" else "Off. Tap to turn it on.")
            wifi.update(!radios.wifi, if (radios.wifi) "On. Tap to turn it off." else "Off")
            bluetooth.update(!radios.bluetooth, if (radios.bluetooth) "On. Tap to turn it off." else "Off")
            val moved = radios.bytesSinceRestart()
            restart.update(freshRestart(), when {
                moved == null -> "Android isn't reporting traffic, so this can't be confirmed."
                freshRestart() -> "Nothing sent or received since the phone started ${radios.minutesSinceRestart} min ago"
                else -> "The phone has been online since it started. With airplane mode on, hold Power and Volume up, then tap Restart."
            })
            cable.update(!radios.usbData, if (radios.usbData) "Unplug it before you open the vault." else "Nothing plugged in that could read data")
            debugging.update(!radios.debugging, if (radios.debugging) "On. Turn it off once this app is installed." else "Off")
            screenLock.update(radios.screenLock, if (radios.screenLock) "On" else "Set a PIN or password on the phone.")
            watching.update(storage.allowed, if (storage.allowed) "On. Afterwards you'll see which apps stored more data." else "Off. Tap, then allow usage access for this app.")
            // Asking Android about this can disconnect another VPN, so only ask once the phone is offline anyway.
            if (blockReady == null && radios.problem() == null) blockReady = NetworkBlock.permissionRequest(this) == null
            blocking.update(blockReady == true, when (blockReady) {
                true -> "On. Anything other apps try to send is thrown away and counted."
                false -> "Off. Tap to allow it. Android calls it a VPN, but it goes nowhere."
                null -> "Can be set up once airplane mode is on."
            })
        }

        val exists = Vault.exists(folder)
        val open = button(if (exists) "Unlock" else "Create vault") {
            val problem = missing()
            if (problem != null) say("$problem.") else {
                val before = work.submit<StorageSnapshot?> { runCatching { storage.snapshot() }.getOrNull() }
                if (exists) showUnlock(before) else showSuggestion(before)
            }
        }
        show(
            screen(
                column(
                    title("Go offline first"),
                    text("The vault only opens on a phone that can't send anything.", color = Ink.FADED),
                    message, airplane, wifi, bluetooth, restart,
                    heading("Worth fixing"), cable, debugging, screenLock,
                    heading("Watching"), watching, blocking,
                ),
                footer(open.wide()),
            ),
            back = null, tick = ::refresh,
        )
    }

    private fun heading(words: String) = text(words, 20f, bold = true).apply { setPadding(0, dp(28), 0, dp(4)) }

    private fun showUnlock(before: Future<StorageSnapshot?>) = askPassphrase("Unlock", "Type your passphrase.", "Open") { typed, prompt ->
        prompt.working("Opening\u2026")
        work.execute {
            val result = runCatching { Vault.unlock(folder, chip, typed) }
            typed.fill(0)
            main.post {
                result.fold({ begin(it, before.get()) }) {
                    prompt.problem((it as? VaultProblem)?.message ?: "The security chip didn't answer. Try again.")
                }
            }
        }
    }

    private fun showSuggestion(before: Future<StorageSnapshot?>) {
        val words = text(Words.suggest().joinToString("\n"), 26f).apply { setPadding(0, dp(24), 0, dp(24)) }
        show(
            screen(
                column(
                    title("Your passphrase"),
                    text("Write these six words on paper, in order. They are the only way in. If you lose them, or lose this phone, nobody can open the vault, including you.", color = Ink.FADED),
                    words,
                    text("You can also use your own passphrase if it has at least $MIN_PASSPHRASE characters.", color = Ink.FADED),
                ),
                footer(link("Different words") { words.text = Words.suggest().joinToString("\n") }, button("Next") { showChoose(before) }.wide()),
            ),
            back = { showChecks() },
        )
    }

    private fun showChoose(before: Future<StorageSnapshot?>): Unit = askPassphrase("Type it in", "Put a space between words.", "Next") { first, prompt ->
        if (first.size < MIN_PASSPHRASE) {
            first.fill(0)
            return@askPassphrase prompt.problem("That's too short. Use the six words, or at least $MIN_PASSPHRASE characters.")
        }
        askPassphrase("Type it again", "This makes sure you have it right.", "Create") { second, again ->
            val same = first.contentEquals(second)
            second.fill(0)
            if (!same) return@askPassphrase again.problem("That isn't the same as the first time. Try again.")
            again.working("Creating the vault\u2026")
            work.execute {
                val result = runCatching { Vault.create(folder, chip, first) }
                main.post {
                    result.fold({ first.fill(0); begin(it, before.get()) }) { again.problem("The vault couldn't be created. Try again.") }
                }
            }
        }
    }

    /** The line under the heading of a passphrase screen. While it is [busy], pressing Enter again does nothing. */
    private class Prompt(private val line: TextView) {
        var busy = false
            private set

        fun working(words: String) { busy = true; line.setTextColor(Ink.FADED); line.text = words }
        fun problem(words: String) { busy = false; line.setTextColor(Ink.ALARM); line.text = words }
    }

    private fun askPassphrase(heading: String, help: String, enter: String, done: (ByteArray, Prompt) -> Unit) {
        val field = SecretField(this)
        val message = text(help, color = Ink.FADED)
        val prompt = Prompt(message)
        val peek = link("Show") {}
        peek.onTap { field.shown = !field.shown; peek.text = if (field.shown) "Hide" else "Show" }
        val body = screen(column(title(heading), message, across(field.wide(), peek)), Keypad(this, enter, field::type, field::delete) {
            if (!prompt.busy) {
                val letters = field.copy()
                val typed = tidyPassphrase(letters)
                letters.fill(' ')
                field.wipe()
                done(typed, prompt)
            }
        })
        show(body, back = { showChecks() }) { field.wipe() }
    }

    // ---- Inside the vault ----------------------------------------------------------------------------------

    private fun showVault(tab: Kind) {
        val open = session ?: return
        val items = open.vault.items.filter { it.kind == tab }
        fun tabTitle(kind: Kind, words: String) = text(words, 26f, if (kind == tab) Ink.PAPER else Ink.FADED, bold = true).apply {
            setPadding(0, dp(24), dp(24), dp(16))
            onTap { if (kind != tab) showVault(kind) }
        }
        val tabs = across(tabTitle(Kind.PHOTO, "Photos"), tabTitle(Kind.NOTE, "Notes")).apply { setPadding(dp(20), 0, dp(20), 0) }
        val content: View = when {
            items.isEmpty() -> text(
                if (tab == Kind.PHOTO) "No photos yet. Take them here and they never touch the phone's gallery."
                else "No notes yet. What you write here never passes through the phone's keyboard.",
                color = Ink.FADED,
            ).apply { setPadding(dp(20), dp(8), dp(20), 0) }
            tab == Kind.PHOTO -> contactSheet(open, items)
            else -> screen(column(*items.map { note ->
                Row(this, null, note.title.ifEmpty { "Untitled" }, whenTaken(note.time)) { openNote(note) }
            }.toTypedArray()), nothing())
        }
        val add = if (tab == Kind.PHOTO) button("Take photo", Ink.EMULSION) { showCamera() } else button("Write note", Ink.EMULSION) { showNote(null, "") }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(tabs)
            addView(content, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(footer(link("Finish") { finishSession() }, add.wide()), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        show(layout, back = { finishSession() })
    }

    private fun whenTaken(time: Long) = DateUtils.formatDateTime(
        this, time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_ABBREV_ALL,
    )

    /** Three across with hairline gaps, like a contact sheet. */
    private fun contactSheet(open: Session, photos: List<Item>) = GridView(this).apply {
        numColumns = 3
        horizontalSpacing = dp(2)
        verticalSpacing = dp(2)
        adapter = object : BaseAdapter() {
            override fun getCount() = photos.size
            override fun getItem(position: Int) = photos[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, reuse: View?, parent: ViewGroup): View {
                val square = reuse as? Square ?: Square()
                val photo = photos[position]
                val ready = open.thumbs[photo.id]
                square.setImageBitmap(ready)
                square.contentDescription = "Photo, ${whenTaken(photo.time)}"
                if (ready == null && open.loading.add(photo.id)) {
                    background(open, { vault -> Pictures.decode(vault.readThumb(photo)) }, tooLate = { it.blank() }, on = reads) { small ->
                        open.thumbs[photo.id] = small
                        open.loading.remove(photo.id)
                        notifyDataSetChanged()
                    }
                }
                return square
            }
        }
        setOnItemClickListener { _, _, position, _ -> showPhoto(photos[position]) }
    }

    private inner class Square : ImageView(this) {
        init { scaleType = ScaleType.CENTER_CROP; setBackgroundColor(Ink.BLUE) }
        override fun onMeasure(width: Int, height: Int) = super.onMeasure(width, width)
    }

    /** Needs two taps, because it can't be undone. [busy] is told when deleting starts, and if it fails. */
    private fun deleteLink(item: Item, busy: (Boolean) -> Unit = {}): TextView {
        val link = link("Delete", Ink.ALARM) {}
        var sure = false
        var deleting = false
        link.onTap {
            val open = session
            if (open == null || deleting) return@onTap
            if (!sure) {
                sure = true
                link.text = "Tap again to delete for good"
                link.postDelayed({ if (!deleting) { sure = false; link.text = "Delete" } }, 4000)
            } else {
                deleting = true
                busy(true)
                link.text = "Deleting\u2026"
                background(open, { it.delete(item) }, failed = {
                    deleting = false
                    sure = false
                    busy(false)
                    link.text = "Couldn't delete. Try again."
                }) { showVault(item.kind) }
            }
        }
        return link
    }

    private fun showPhoto(item: Item) {
        val open = session ?: return
        val holder = FrameLayout(this).apply { addView(text("Opening\u2026", color = Ink.FADED).apply { setPadding(dp(20), dp(24), 0, 0) }) }
        var shown: Bitmap? = null
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(holder, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(footer(link("Back") { showVault(Kind.PHOTO) }, text(whenTaken(item.time), 14f, Ink.FADED).wide(), deleteLink(item)), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        show(layout, back = { showVault(Kind.PHOTO) }) { shown?.blank() }
        background(open, { vault ->
            val jpeg = vault.readPhoto(item)
            try { Pictures.decode(jpeg) } finally { jpeg.fill(0) }
        }, failed = { holder.removeAllViews(); holder.addView(text(it, color = Ink.ALARM).apply { setPadding(dp(20), dp(24), dp(20), 0) }) }, tooLate = { it.blank() }, on = reads) { photo ->
            if (!layout.isAttachedToWindow) return@background photo.blank()
            shown = photo
            holder.removeAllViews()
            holder.addView(PhotoView(this, photo))
        }
    }

    // ---- Camera --------------------------------------------------------------------------------------------

    private fun showCamera(front: Boolean = false) {
        val open = session ?: return
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            afterPermission = { showCamera(front) }
            return requestPermissions(arrayOf(Manifest.permission.CAMERA), ASK_CAMERA)
        }
        val status = text("", 14f, Ink.FADED).apply { textAlignment = View.TEXT_ALIGNMENT_CENTER; setPadding(0, dp(12), 0, 0) }
        val surface = SurfaceView(this)
        val camera = try {
            StillCamera(this, surface, front) { problem -> main.post { status.text = problem } }
        } catch (e: Exception) {
            return showVault(Kind.PHOTO)
        }
        val shutter = View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ink.EMULSION) }
            contentDescription = "Take photo"
        }
        shutter.onTap {
            status.text = "Hold still"
            camera.take { jpeg ->
                main.post { status.text = "Encrypting\u2026" }
                work.execute {
                    val saved = runCatching {
                        val thumb = Pictures.thumb(jpeg)
                        open.vault.addPhoto(jpeg, thumb, System.currentTimeMillis())
                        thumb.fill(0)
                    }
                    jpeg.fill(0)
                    main.post { status.text = if (saved.isSuccess) "Saved in the vault" else "That photo couldn't be saved" }
                }
            }
        }
        val controls = across(
            link("Back") { showVault(Kind.PHOTO) }.wide(),
            shutter.apply { layoutParams = LinearLayout.LayoutParams(dp(76), dp(76)) },
            link("Flip") { showCamera(!front) }.wide(),
        ).apply { setPadding(0, dp(12), 0, dp(20)) }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(UprightPreview(this@MainActivity, surface, camera.previewSize, camera.sensorTurn), LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(status, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(controls, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        show(layout, back = { showVault(Kind.PHOTO) }) { camera.close() }
    }

    override fun onRequestPermissionsResult(code: Int, names: Array<String>, results: IntArray) {
        if (code == ASK_CAMERA && results.firstOrNull() == PackageManager.PERMISSION_GRANTED) afterPermission?.invoke()
        else Toast.makeText(this, "Allow the camera for ColdShutter in Settings to take photos.", Toast.LENGTH_LONG).show()
        afterPermission = null
    }

    // ---- Notes ---------------------------------------------------------------------------------------------

    private fun openNote(note: Item) {
        val open = session ?: return
        background(open, { it.readNote(note) }) { showNote(note, it) }
    }

    private fun showNote(old: Item?, before: String) {
        val open = session ?: return
        val edit = SealedEdit(this, before).apply { hint = "Write something"; setPadding(dp(20), dp(8), dp(20), dp(20)) }
        val message = text("", 14f, Ink.ALARM)
        var finished = false // already being saved or deleted
        fun changed() = !finished && edit.text.toString().let { it != before && it.isNotBlank() }

        fun saveAndGoBack() {
            if (finished) return
            if (!changed()) return showVault(Kind.NOTE)
            finished = true
            val words = edit.text.toString()
            background(open, { it.saveNote(old, words, System.currentTimeMillis()) }, failed = { finished = false; message.text = it }) { showVault(Kind.NOTE) }
        }
        val delete = if (old != null) deleteLink(old) { finished = it } else nothing()
        val top = across(link("Done") { saveAndGoBack() }, message.wide(), delete).apply { setPadding(dp(4), dp(8), dp(4), 0) }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(top, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(edit, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(Keypad(this@MainActivity, "Return", edit::type, edit::delete) { edit.type("\n") }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        show(layout, back = ::saveAndGoBack) { locking ->
            // Locking mid-sentence keeps what was typed.
            if (locking && changed()) runCatching { open.vault.saveNote(old, edit.text.toString(), System.currentTimeMillis(), hurry = true) }
            edit.forget()
        }
        edit.requestFocus()
    }

    // ---- Afterwards ----------------------------------------------------------------------------------------

    private fun finishSession() {
        val open = session ?: return
        show(screen(column(title("Locking"), text("Measuring what changed while the vault was open\u2026", color = Ink.FADED)), nothing()), back = {})
        background(open, { storage.snapshot() }, failed = { lock() }) { after ->
            val moved = open.tripwire.bytesMoved
            val tried = NetworkBlock.attempts(this)
            val blocked = NetworkBlock.permissionRequest(this) == null
            val report = if (open.storageBefore != null && after != null) compare(open.storageBefore, after, packageName) else null
            lock()
            showReport(moved, tried, blocked, report)
        }
    }

    private fun showReport(moved: Long, tried: List<Pair<String, Int>>, blocked: Boolean, storage: StorageReport?) {
        val rows = ArrayList<View>()
        rows += title("Locked")
        rows += text("Restart the phone before you go back online. That clears anything another program was only holding in memory.")
        rows += heading("Network")
        rows += Row(this, moved <= Radios.NOTHING_MUCH, "Left or reached the phone", if (moved == 0L) "Nothing" else readableSize(moved))
        if (!blocked) rows += text("The network block was off, so attempts weren't counted.", 14f, Ink.FADED)
        else if (tried.isEmpty()) rows += Row(this, true, "Tried to send something", "Nobody")
        else tried.forEach { (name, packets) -> rows += Row(this, null, this.storage.label(name), "Tried to send $packets ${if (packets == 1) "packet" else "packets"}. All thrown away.") }

        rows += heading("Storage")
        if (storage == null) {
            rows += text("The storage watch was off, so this wasn't measured.", 14f, Ink.FADED)
        } else {
            rows += text(
                "Apps save small things all the time. Anything marked could hold a shrunken photo. To learn what's normal for your phone, open the vault once and take nothing.",
                14f, Ink.FADED,
            )
            for (growth in storage.apps.filter { it.bytes >= 1_000 }.take(30)) {
                val app = Uri.fromParts("package", growth.name, null)
                rows += Row(this, !growth.worthALook, this.storage.label(growth.name), "Stored ${readableSize(growth.bytes)} more. Tap to clear its storage.") {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app))
                }
            }
            rows += Row(this, !storage.shared.worthALook, storage.shared.name, readableChange(storage.shared.bytes))
            rows += Row(this, null, storage.system.name, "About ${readableChange(storage.system.bytes)}. Includes the camera process, whose folder no app can open.")
            rows += Row(this, null, "This vault", "${readableChange(storage.ours)}, all encrypted")
        }
        rows += heading("Vault key")
        val inChip = runCatching { chip.inSeparateChip() }.getOrDefault(false)
        rows += text(if (inChip) "Kept in the phone's separate security chip." else "Kept in the main processor's secure area. This phone didn't offer a separate chip.", 14f, Ink.FADED)
        show(screen(column(*rows.toTypedArray()), footer(button("Close") { finishAndRemoveTask() }.wide())), back = { finishAndRemoveTask() }, keep = true)
    }

    @Deprecated("Android's replacement needs an extra library")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        if (code == ASK_BLOCK) showChecks()
    }

    private companion object {
        const val LOCK_AFTER = 120_000L
        const val ASK_BLOCK = 1
        const val ASK_CAMERA = 2
    }
}
