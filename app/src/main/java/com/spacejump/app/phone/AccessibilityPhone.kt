// Changed for the private build of SpaceJump (2026-12-22): no screenshot, no image in any
// request, one allowed host. See MODIFICATIONS.md.
package com.spacejump.app.phone

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.net.Uri
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.os.SystemClock
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import com.spacejump.app.agent.AppMatch
import com.spacejump.app.agent.Guard
import com.spacejump.app.model.Dir
import com.spacejump.app.model.Move
import com.spacejump.app.model.Looks
import com.spacejump.app.model.Screen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class AccessibilityPhone(
    private val service: AccessibilityService,
    private val payments: PaymentPolicy,
    private val stopSession: () -> Unit,
    private val disableAccess: () -> Unit,
) : PhoneControl {
    private var invalid = false

    fun invalidate() {
        invalid = true
        readings.clear()
    }

    private fun appPackages() = service.windows
        .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        .map { it.root?.packageName?.toString() }

    private fun stopForPayment(protectedApp: Boolean = false): Nothing {
        if (!invalid) {
            invalidate()
            if (protectedApp) disableAccess() else stopSession()
        }
        throw PhoneException(if (protectedApp) "SpaceJump stopped for an excluded app." else "SpaceJump stopped. Handle payments yourself.")
    }

    private fun checkWindows() {
        val active = frontPackage()
        val apps = appPackages()
        if (invalid || payments.protects(active) || apps.any(payments::protects)) stopForPayment(protectedApp = true)
        if (!payments.permits(active, apps)) {
            throw PhoneException("Cannot verify the active app")
        }
    }

    private fun checkPackage(pkg: String?) {
        if (payments.protects(pkg)) stopForPayment(protectedApp = true)
        if (pkg.isNullOrBlank()) throw PhoneException("Unknown app")
    }

    private fun checkNode(node: AccessibilityNodeInfo) {
        checkWindows()
        checkPackage(node.packageName?.toString())
    }


    @Volatile
    private var lastEventAt = 0L
    private var apps: List<Pair<String, String>>? = null
    private val readings = LinkedHashMap<Long, Reading>()

    /** Called by the service for every accessibility event, so [waitQuiet] knows when the screen settles. */
    fun noteEvent() {
        lastEventAt = SystemClock.elapsedRealtime()
    }

    private fun bounds(): Rect = Rect(service.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds)

    override suspend fun capture(): Screen {
        val size = bounds()
        val (roots, active) = roots(size)
        checkWindows()
        roots.forEach { checkPackage(it.packageName?.toString()) }
        val reading = withContext(Dispatchers.Default) { ScreenReader(size).read(roots) }
        checkWindows()
        if (Guard.paymentScreen(reading.elements)) stopForPayment()
        val pkgs = roots.map { it.packageName?.toString().orEmpty() }.filter { it.isNotEmpty() }.distinct()
        val pkg = active.ifEmpty { pkgs.firstOrNull().orEmpty() }
        val takenAt = SystemClock.elapsedRealtimeNanos()
        readings[takenAt] = reading
        while (readings.size > 4) readings.remove(readings.keys.first())
        val label = if (pkgs.size > 1) pkgs.joinToString(" and ") { labelOf(it) } + ", split screen" else labelOf(pkg)
        return Screen(
            widthPx = size.width(),
            heightPx = size.height(),
            elements = reading.elements,
            appLabel = label,
            pkg = pkg,
            keyboard = service.windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD },
            takenAt = takenAt,
            pkgs = pkgs.ifEmpty { listOf(pkg) },
            hiddenNote = if (reading.elements.count { it.name.isNotBlank() } < HIDDEN_NAMED) describeHidden(roots) else null,
        )
    }

    /**
     * When an app shows almost nothing to accessibility, what it does show: how many views, of
     * which kinds, whether a text box is among them. It tells apart an app drawn by its own engine
     * (Flutter, a game, a web page) from one whose views simply have no labels.
     */
    private fun describeHidden(roots: List<AccessibilityNodeInfo>): String {
        val kinds = mutableMapOf<String, Int>()
        var total = 0
        var editable = 0
        var clickable = 0
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { addAll(roots) }
        while (queue.isNotEmpty() && total < LIVE_MAX_NODES) {
            val n = queue.removeFirst()
            total++
            val kind = n.className?.toString()?.substringAfterLast('.') ?: "?"
            kinds[kind] = (kinds[kind] ?: 0) + 1
            if (n.isEditable) editable++
            if (n.isClickable) clickable++
            for (i in 0 until n.childCount) n.getChild(i)?.let(queue::add)
        }
        val top = kinds.entries.sortedByDescending { it.value }.take(5).joinToString(", ") { "${it.key} ${it.value}" }
        val keyboard = service.windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        return "$total views ($top), $clickable clickable, $editable text boxes, keyboard ${if (keyboard) "open" else "closed"}"
    }

    /**
     * The windows to read: both apps when the screen is split, otherwise the active one. Right
     * after an app opens, Android can briefly report no active window, so this retries for a
     * moment and falls back to the largest app window instead of failing.
     */
    private suspend fun roots(size: Rect): Pair<List<AccessibilityNodeInfo>, String> {
        repeat(ROOT_TRIES) {
            val apps = appWindows()
            val active = service.rootInActiveWindow
            val activePkg = active?.packageName?.toString().orEmpty()
            val panes = SplitState.panes(apps.map { it.first }, size.width(), size.height())
            if (panes.size >= 2) {
                val roots = panes.mapNotNull { pane -> apps.firstOrNull { it.first == pane }?.second }
                if (roots.size >= 2) return roots to activePkg
            }
            if (active != null) return listOf(active) to activePkg
            apps.maxByOrNull { it.first.area }?.let { return listOf(it.second) to it.first.pkg }
            delay(ROOT_RETRY_MS)
        }
        throw PhoneException("Can't read the screen right now")
    }

    private fun appWindows(): List<Pair<Win, AccessibilityNodeInfo>> = service.windows.mapNotNull { w ->
        if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) return@mapNotNull null
        val root = w.root ?: return@mapNotNull null
        val r = Rect()
        w.getBoundsInScreen(r)
        Win(Win.Kind.APP, root.packageName?.toString().orEmpty(), r.left, r.top, r.right, r.bottom) to root
    }

    private fun windowsNow(): List<Win> = service.windows.map { w ->
        val r = Rect()
        w.getBoundsInScreen(r)
        val kind = when (w.type) {
            AccessibilityWindowInfo.TYPE_APPLICATION -> Win.Kind.APP
            AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER -> Win.Kind.DIVIDER
            else -> Win.Kind.OTHER
        }
        val pkg = if (kind == Win.Kind.APP) w.root?.packageName?.toString().orEmpty() else ""
        Win(kind, pkg, r.left, r.top, r.right, r.bottom)
    }

    private fun splitNow(): Boolean {
        val b = bounds()
        return SplitState.isSplit(windowsNow(), b.width(), b.height())
    }

    override suspend fun fingerprint(): Int = capture().fingerprint


    /** True when the screen sent any change within [ms] after [since]. */
    private suspend fun eventSince(since: Long, ms: Long): Boolean {
        val until = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < until) {
            if (lastEventAt > since) return true
            delay(50)
        }
        return lastEventAt > since
    }

    override suspend fun waitQuiet() {
        val start = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime() - start < QUIET_MAX_MS) {
            if (SystemClock.elapsedRealtime() - lastEventAt >= QUIET_GAP_MS) return
            delay(60)
        }
    }

    override suspend fun perform(move: Move, screen: Screen) {
        checkWindows()
        screen.pkgs.forEach(::checkPackage)
        if (Guard.paymentAction(move, screen)) stopForPayment()
        when (move) {
            is Move.Tap -> {
                val e = screen.element(move.id) ?: throw PhoneException("No element ${move.id} on this screen")
                val node = readings[screen.takenAt]?.nodes?.get(move.id)
                val before = lastEventAt
                if (e.editable || node == null || !clickNode(node)) {
                    tap(e.cx.toFloat(), e.cy.toFloat())
                } else if (!move.sensitive && !e.toggle && Guard.review(move, screen, null) == null && !eventSince(before, CLICK_ANSWER_MS)) {
                    // Some apps report an accessibility click as done and then ignore it: nothing
                    // on screen moved. Tap the same spot the way a finger does.
                    tap(e.cx.toFloat(), e.cy.toFloat())
                }
            }
            is Move.TapAt -> tap(screen.px(move.gx).toFloat(), screen.py(move.gy).toFloat())
            is Move.Type -> type(move.text, move.submit, screen)
            is Move.Scroll -> {
                val scroller = readings[screen.takenAt]?.scroller
                if (!scrollNode(scroller, move.dir)) scroll(move.dir)
            }
            is Move.Launch -> launch(move.app, beside = false)
            is Move.Search -> search(move.app, move.query)
            is Move.Split -> split(move.app)
            Move.Back -> global(AccessibilityService.GLOBAL_ACTION_BACK, "Back")
            Move.Home -> global(AccessibilityService.GLOBAL_ACTION_HOME, "Home")
            Move.Recents -> {
                global(AccessibilityService.GLOBAL_ACTION_RECENTS, "Recent apps")
                delay(350)
            }
            is Move.Pause, is Move.Talk -> Unit
        }
        noteEvent()
    }

    // ---- touch ----

    private suspend fun clickNode(node: AccessibilityNodeInfo): Boolean {
        if (!node.refresh() || !node.isVisibleToUser || !node.isEnabled) return false
        val target = generateSequence(node) { it.parent }.take(4).firstOrNull { it.isClickable } ?: return false
        checkNode(target)
        if (!target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return false
        delay(60)
        return true
    }

    private suspend fun scrollNode(node: AccessibilityNodeInfo?, dir: Dir): Boolean {
        if (node == null || !node.refresh()) return false
        val action = when (dir) {
            Dir.DOWN, Dir.RIGHT -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            Dir.UP, Dir.LEFT -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }
        if (dir == Dir.LEFT || dir == Dir.RIGHT) return false
        checkNode(node)
        if (!node.performAction(action)) return false
        delay(150)
        return true
    }

    private suspend fun tap(x: Float, y: Float) {
        stroke(Path().apply { moveTo(x, y) }, 50)
        delay(60)
    }

    private suspend fun scroll(dir: Dir) {
        val b = bounds()
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        val p = Path()
        when (dir) {
            Dir.DOWN -> { p.moveTo(w / 2, h * 0.75f); p.lineTo(w / 2, h * 0.28f) }
            Dir.UP -> { p.moveTo(w / 2, h * 0.28f); p.lineTo(w / 2, h * 0.75f) }
            Dir.RIGHT -> { p.moveTo(w * 0.85f, h / 2); p.lineTo(w * 0.15f, h / 2) }
            Dir.LEFT -> { p.moveTo(w * 0.15f, h / 2); p.lineTo(w * 0.85f, h / 2) }
        }
        stroke(p, 300)
        delay(120)
    }

    /** Called with true just before a finger touch and false right after, to move SpaceJump's own windows aside. */
    var aside: ((Boolean) -> Unit)? = null

    private suspend fun stroke(path: Path, ms: Long) {
        checkWindows()
        val moved = aside
        if (moved != null) {
            withContext(Dispatchers.Main) { moved(true) }
            delay(ASIDE_SETTLE_MS)
        }
        val done = try {
            touch(path, ms)
        } finally {
            if (moved != null) withContext(Dispatchers.Main + NonCancellable) { moved(false) }
        }
        if (!done) throw PhoneException("The touch was interrupted")
    }

    private suspend fun touch(path: Path, ms: Long): Boolean =
        suspendCancellableCoroutine<Boolean> { cont ->
            val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms)).build()
            val sent = service.dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            }, null)
            if (!sent && cont.isActive) cont.resume(false)
        }

    private fun global(action: Int, what: String) {
        checkWindows()
        if (!service.performGlobalAction(action)) throw PhoneException("$what didn't work here")
    }

    // ---- text ----

    private suspend fun type(text: String, submit: Boolean, screen: Screen?) {
        val field = awaitField(screen)
        if (field != null) {
            try {
                fill(field, text, submit)
                return
            } catch (e: PhoneException) {
                if (e.message?.contains("passwords") == true || !typeThroughKeyboard(text, submit)) throw e
                return
            }
        }
        // The box has the keyboard but doesn't show itself to accessibility (apps with their own
        // widgets, like Swiggy's search): type into it the way a keyboard does.
        if (typeThroughKeyboard(text, submit)) return
        throw PhoneException("No text field is selected: tap one first")
    }

    private val passwordTypes = setOf(
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
        InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
    )

    /** A text box has the keyboard open, so typing can go in through it (Android 13 and newer). */
    private fun keyboardReady(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val im = service.inputMethod ?: return false
        val info = im.currentInputEditorInfo ?: return false
        return im.currentInputStarted && info.packageName != service.packageName
    }

    /** Types the way a keyboard does, into whatever box has the keyboard. False when none has. */
    private suspend fun typeThroughKeyboard(text: String, submit: Boolean): Boolean {
        if (!keyboardReady()) return false
        val im = service.inputMethod ?: return false
        val info = im.currentInputEditorInfo ?: return false
        val kind = info.inputType and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)
        if (kind in passwordTypes) throw PhoneException("SpaceJump never types passwords. Please type it yourself")
        checkWindows()
        checkPackage(info.packageName)
        val input = im.currentInputConnection ?: return false
        // Replaces what the box holds, like the other way of typing.
        input.performContextMenuAction(android.R.id.selectAll)
        input.commitText(text, 1, null)
        delay(120)
        if (submit) {
            val action = (info.imeOptions and EditorInfo.IME_MASK_ACTION)
                .takeIf { it != EditorInfo.IME_ACTION_NONE && it != EditorInfo.IME_ACTION_UNSPECIFIED }
                ?: EditorInfo.IME_ACTION_SEARCH
            input.performEditorAction(action)
        }
        return true
    }

    private suspend fun fill(field: AccessibilityNodeInfo, text: String, submit: Boolean) {
        if (field.isPassword) throw PhoneException("SpaceJump never types passwords. Please type it yourself")
        // The field's old text is replaced, not added to: typing the same name again into a search
        // box that already holds it used to make "NameName" and nothing matched.
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        checkNode(field)
        if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            throw PhoneException("This field won't take text")
        }
        delay(100)
        if (submit) checkNode(field)
        if (submit && !field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) {
            throw PhoneException("Typed, but this keyboard has no action key to press")
        }
    }

    /**
     * The field to type into. A tap that opens a search page is followed straight away by the
     * typing, while the new page is still sliding in, so this waits a moment for its field: the
     * one with focus, or the only (search) field on the live screen, which it then selects.
     */
    private suspend fun awaitField(screen: Screen?): AccessibilityNodeInfo? {
        val until = SystemClock.elapsedRealtime() + FIELD_WAIT_MS
        var first = true
        while (true) {
            service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let { return it }
            if (first && screen != null) focusOnlyField(screen)?.let { return it }
            first = false
            val (nodes, views) = liveViews()
            val i = SearchEntry.field(views)
            if (i >= 0) return select(nodes[i])
            // No box shows itself, but one has the keyboard: the caller types through the keyboard.
            if (keyboardReady()) return null
            if (SystemClock.elapsedRealtime() >= until) return null
            delay(150)
        }
    }

    private suspend fun select(node: AccessibilityNodeInfo): AccessibilityNodeInfo {
        checkNode(node)
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        delay(200)
        return service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: node
    }

    /** The views of the app in front as they are now, not as the last reading saw them. */
    private fun liveViews(): Pair<List<AccessibilityNodeInfo>, List<SearchEntry.View>> {
        // The active window and every app window: a search page can open as a window of its own.
        val roots = (listOfNotNull(service.rootInActiveWindow) + appWindows().map { it.second })
            .filter { it.packageName?.toString().let { p -> !p.isNullOrEmpty() && p != service.packageName } }
            .distinctBy { it.windowId }
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { addAll(roots) }
        while (queue.isNotEmpty() && nodes.size < LIVE_MAX_NODES) {
            val n = queue.removeFirst()
            if (n.isVisibleToUser) nodes.add(n)
            for (i in 0 until n.childCount) n.getChild(i)?.let(queue::add)
        }
        val r = Rect()
        val views = nodes.map { n ->
            n.getBoundsInScreen(r)
            SearchEntry.View(
                text = n.text?.toString().orEmpty(),
                desc = n.contentDescription?.toString().orEmpty(),
                hint = n.hintText?.toString().orEmpty(),
                id = n.viewIdResourceName.orEmpty(),
                editable = n.isEditable,
                top = r.top,
                width = r.width(),
                height = r.height(),
                focused = n.isFocused,
                takesText = n.className?.contains("EditText") == true ||
                    n.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT },
            )
        }
        return nodes to views
    }

    private suspend fun focusOnlyField(screen: Screen): AccessibilityNodeInfo? {
        val reading = readings[screen.takenAt] ?: return null
        val fields = screen.elements.filter { it.editable }
        if (fields.size != 1) return null
        val node = reading.nodes[fields[0].id] ?: return null
        if (!node.refresh()) return null
        checkNode(node)
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        checkNode(node)
        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        delay(250)
        return service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: node
    }

    // ---- apps ----

    private fun installed(): List<Pair<String, String>> {
        apps?.let { return it }
        val pm = service.packageManager
        val list = pm.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), PackageManager.MATCH_ALL
        ).map { it.loadLabel(pm).toString() to it.activityInfo.packageName }.distinctBy { it.second }
        apps = list
        return list
    }

    override suspend fun appNames(): List<String> = installed().map { it.first }

    override suspend fun installedApps(): List<AppMatch.App> = installed().map { AppMatch.App(it.first, it.second) }

    private fun match(name: String): AppMatch.Result =
        AppMatch.find(name, installed().map { AppMatch.App(it.first, it.second) })

    /** The package for an app name the user said, allowing for speech getting it slightly wrong. */
    private fun resolve(name: String): String {
        var result = match(name)
        if (result == AppMatch.Result.None) {
            apps = null
            result = match(name)
        }
        return when (result) {
            is AppMatch.Result.Found -> result.app.pkg
            is AppMatch.Result.Unsure -> throw PhoneException(
                "\"$name\" could be " + result.choices.joinToString(" or ") { it.label } + ". Ask the user which one"
            )
            AppMatch.Result.None -> throw PhoneException("No app called \"$name\" is installed. Ask the user which app they mean")
        }
    }

    /** Opens an app straight on its search results, for apps whose search can be opened by a link. */
    private suspend fun search(name: String, query: String) {
        val pkg = resolve(name)
        checkPackage(pkg)
        val q = Uri.encode(query)
        val link = when (pkg) {
            "com.google.android.youtube" -> "https://www.youtube.com/results?search_query=$q"
            "com.android.vending" -> "market://search?q=$q"
            "com.google.android.apps.maps" -> "geo:0,0?q=$q"
            "com.android.chrome" -> "https://www.google.com/search?q=$q"
            "com.spotify.music" -> "spotify:search:$q"
            else -> {
                searchInside(pkg, name, query)
                return
            }
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link)).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        checkWindows()
        try {
            service.startActivity(intent)
        } catch (e: Exception) {
            throw PhoneException("This app didn't open its search: open it and use its search box")
        }
        if (waitFor(4000) { SplitState.shows(windowsNow(), pkg) }) delay(600)
    }

    /**
     * Apps without a search link: open the app, find its search bar, open it, type and press
     * search, checking each step on the live screen. When a step can't be done the app is left
     * open, so the model carries on from what's on screen.
     */
    private suspend fun searchInside(pkg: String, name: String, query: String) {
        startApp(pkg, name, beside = false)
        if (!waitFor(5000) { frontPackage() == pkg }) throw PhoneException("\"$name\" didn't open")
        // Apps often show a splash screen first: wait for a search bar to appear on the real one.
        var entry: AccessibilityNodeInfo? = null
        val until = SystemClock.elapsedRealtime() + ENTRY_WAIT_MS
        while (entry == null && SystemClock.elapsedRealtime() < until) {
            delay(250)
            if (frontPackage() != pkg) continue
            val (nodes, views) = liveViews()
            val i = SearchEntry.pick(views, bounds().height())
            if (i >= 0) entry = nodes[i]
        }
        val found = entry ?: throw PhoneException("Opened $name, but no search bar showed on its first screen. Find the search on the screen")
        checkNode(found)
        if (!found.isEditable && !clickNode(found)) {
            val r = Rect()
            found.getBoundsInScreen(r)
            tap(r.exactCenterX(), r.exactCenterY())
        }
        try {
            type(query, submit = true, screen = null)
        } catch (e: PhoneException) {
            if (e.message?.startsWith("No text field") == true) {
                throw PhoneException("Opened $name's search, but its text box didn't show. Look at the screen")
            }
            throw e
        }
        delay(400)
    }

    override suspend fun closeFrontApp(selfPkg: String) {
        val front = frontPackage()
        val launcher = homePackage()
        if (front.isNotEmpty() && front != selfPkg && front != launcher) {
            global(AccessibilityService.GLOBAL_ACTION_RECENTS, "Recent apps")
            delay(600)
            val b = bounds()
            val p = Path().apply {
                moveTo(b.width() / 2f, b.height() * 0.5f)
                lineTo(b.width() / 2f, b.height() * 0.08f)
            }
            try {
                stroke(p, 220)
            } catch (e: PhoneException) {
                // The swipe didn't land: going home still gets the app out of the way.
            }
            delay(350)
        }
        global(AccessibilityService.GLOBAL_ACTION_HOME, "Home")
        noteEvent()
    }

    override suspend fun dismissRecentCards(selfPkg: String, max: Int): Int {
        val b = bounds()
        var closed = 0
        repeat(max) {
            val before = capture()
            val p = Path().apply {
                moveTo(b.width() / 2f, b.height() * 0.5f)
                lineTo(b.width() / 2f, b.height() * 0.06f)
            }
            try {
                stroke(p, 200)
            } catch (e: PhoneException) {
                return closed
            }
            delay(450)
            val after = capture()
            // The same screen after a swipe: nothing was left to close, or the swipe isn't how this phone does it.
            if (after.contentPrint == before.contentPrint) return closed
            closed++
            // An empty recents screen closes itself and shows the home screen.
            if (after.pkg != before.pkg) return closed
        }
        return closed
    }

    private fun homePackage(): String = try {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        service.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName.orEmpty()
    } catch (e: Exception) {
        ""
    }

    private fun startApp(pkg: String, name: String, beside: Boolean) {
        val intent = service.packageManager.getLaunchIntentForPackage(pkg)
            ?: throw PhoneException("\"$name\" can't be opened")
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (beside) intent.addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
        else intent.addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        checkWindows()
        service.startActivity(intent)
    }

    private suspend fun waitFor(ms: Long, test: () -> Boolean): Boolean {
        val until = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < until) {
            if (test()) return true
            delay(100)
        }
        return test()
    }

    private suspend fun launch(name: String, beside: Boolean) {
        val pkg = resolve(name)
        checkPackage(pkg)
        startApp(pkg, name, beside)
        if (waitFor(4000) { SplitState.shows(windowsNow(), pkg) }) delay(200)
    }

    private fun frontPackage(): String = service.rootInActiveWindow?.packageName?.toString().orEmpty()

    /**
     * Puts [name] beside the app in front. Phones differ, so this tries in order:
     * 1. Already split: open the app in the other half.
     * 2. Android's split screen shortcut, then wait until the screen really splits.
     * 3. Open the app with the "launch beside" flag: on Android 12L and newer this splits a
     *    full-screen app by itself on many phones.
     * Each step is checked against the windows on screen, so success is never assumed.
     */
    private suspend fun split(name: String) {
        val pkg = resolve(name)
        checkPackage(pkg)
        val front = frontPackage()
        if (splitNow()) {
            startApp(pkg, name, beside = true)
            if (!waitFor(3000) { SplitState.shows(windowsNow(), pkg) }) throw PhoneException("\"$name\" didn't open in the other half")
            delay(200)
            return
        }
        if (front == pkg) throw PhoneException("\"$name\" is the app in front. Open the other app first, then split with \"$name\"")

        checkWindows()
        val toggled = service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN) &&
            waitFor(2000) { splitNow() }
        if (toggled) delay(250)
        startApp(pkg, name, beside = true)
        if (waitFor(3000) { splitNow() && SplitState.shows(windowsNow(), pkg) }) {
            delay(200)
            return
        }
        throw PhoneException(
            if (frontPackage() == pkg) "\"$name\" opened full screen: this phone didn't split by itself. Try recents and the app card's split option"
            else "This phone didn't split the screen. Try recents and the app card's split option"
        )
    }

    private fun labelOf(pkg: String): String {
        if (pkg.isEmpty()) return ""
        return try {
            val pm = service.packageManager
            "${pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0))} ($pkg)"
        } catch (e: PackageManager.NameNotFoundException) {
            pkg
        }
    }

    companion object {
        /** Fewer named views than this: the screen hides itself, and the log says what it shows. */
        const val HIDDEN_NAMED = 4
        /** The screen counts as settled after this long with no accessibility events... */
        const val QUIET_GAP_MS = 200L
        /** How long typing waits for a field that a tap has just opened. */
        const val FIELD_WAIT_MS = 2500L
        /** Time for Android to see SpaceJump's windows as moved aside before the touch lands. */
        const val ASIDE_SETTLE_MS = 48L
        /** How long a click has to show any change on screen before it's tapped again like a finger. */
        const val CLICK_ANSWER_MS = 700L
        /** How long a search waits for an app's first screen to show its search bar. */
        const val ENTRY_WAIT_MS = 6000L
        const val LIVE_MAX_NODES = 500
        /** ...or after this long at most, because video and animations never stop sending events. */
        const val QUIET_MAX_MS = 700L
        const val ROOT_TRIES = 15
        const val ROOT_RETRY_MS = 100L
    }
}
