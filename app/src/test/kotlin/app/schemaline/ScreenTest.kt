package app.schemaline

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import app.schemaline.data.Draft
import app.schemaline.data.Link
import app.schemaline.data.Server
import app.schemaline.data.Settings
import app.schemaline.data.Vault
import app.schemaline.tds.Connection
import java.io.File
import java.time.Duration
import javax.crypto.KeyGenerator
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

const val PHONE = "w360dp-h740dp-xhdpi"

/** Wider windows measure a dialog twice, and the test tool then waits forever for one that has a text field. */
const val SMALL_PHONE = "w320dp-h640dp-xhdpi"
const val TABLET = "w1280dp-h800dp-mdpi"

/** The whole interface in a window of the given size. */
abstract class ScreenTest(qualifiers: String = PHONE) {
    init {
        RuntimeEnvironment.setQualifiers(qualifiers)
        // The tool that waits for a page to stand still gives up after a minute, which is long. It is only there when the tests run.
        Class.forName("androidx.test.espresso.IdlingPolicies").getMethod("setMasterPolicyTimeout", Long::class.java, java.util.concurrent.TimeUnit::class.java).invoke(null, 10L, java.util.concurrent.TimeUnit.SECONDS)
    }

    /** Without animations, like a phone whose owner has switched them off. A circle that turns would keep the tests waiting for its end. */
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>(object : MotionDurationScale { override val scaleFactor = 0f })
    protected val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val key = KeyGenerator.getInstance("AES").generateKey()
    protected val app = Schemaline(context, File(context.filesDir, "test"), Vault { key })
    protected val nav = Nav()
    protected val server by lazy { Server("w", "Workshop server", "${login.host},${login.port}", login.user, trust = true) }

    private var opened = false

    protected fun text(@StringRes id: Int, vararg args: Any) = context.getString(id, *args)

    protected fun open(settings: Settings = Settings()) {
        app.store.change { copy(settings = settings) }
        rule.setContent { Root(app, nav) }
        opened = true
        settle()
    }

    /** A server that is connected already. */
    protected fun connected(): Link {
        workshop().close()
        val sealed = server.copy(secret = app.vault.seal(login.password), used = 1)
        app.store.change(sealed)
        return Link(login.copy(trust = true), Connection.open(login.copy(trust = true))).also { app.links[server.id] = it }
    }

    /** An open query of the workshop. */
    protected fun draft(sql: String, title: String = "Query 1", notebook: Boolean = false): Draft = app.new(title, sql, server.id, "Workshop", notebook)

    /** Lets what runs in the background answer, and the page show it. */
    protected fun settle() = repeat(5) {
        Thread.sleep(20)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        rule.mainClock.advanceTimeBy(100)
        rule.waitForIdle()
    }

    /** What is on the screen, with what a screen reader says. */
    protected fun shown(): List<String> {
        fun texts(n: SemanticsNode): List<String> =
            n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + listOfNotNull(n.config.getOrNull(SemanticsProperties.InputText)?.text) +
                n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + n.children.flatMap(::texts)
        return rule.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().flatMap(::texts)
    }

    /** The fields for scripts on the screen. They are no part of Compose. */
    protected fun fields(): List<EditText> {
        fun inside(view: View): List<EditText> = if (view is ViewGroup) List(view.childCount, view::getChildAt).flatMap(::inside) else listOfNotNull(view as? EditText)
        return rule.runOnUiThread { inside(rule.activity.window.decorView) }
    }

    protected fun until(what: String, done: () -> Boolean) {
        repeat(100) {
            settle()
            if (done()) return
        }
        shoot("failure")
        throw AssertionError("No $what in ${shown()}")
    }

    /** Waits until something that contains [part] is on the screen. */
    protected fun see(part: String) = until(part) { shown().any { part in it } }
    protected fun see(@StringRes id: Int) = see(text(id))

    protected fun find(label: String): SemanticsNodeInteraction {
        val all = rule.onAllNodes((hasText(label) or hasContentDescription(label)) and hasClickAction())
        until("button $label") { all.fetchSemanticsNodes().isNotEmpty() }
        return all[0]
    }

    private fun bring(node: SemanticsNodeInteraction) {
        try {
            node.performScrollTo()
        } catch (_: AssertionError) {
            // It is on a page that does not scroll.
        }
    }

    protected fun tap(label: String) {
        val node = find(label)
        bring(node)
        node.performClick()
        settle()
    }

    protected fun tap(@StringRes id: Int) = tap(text(id))

    protected fun type(@StringRes label: Int, new: String) {
        rule.onNode(hasText(text(label)) and hasSetTextAction()).also(::bring).performTextReplacement(new)
        settle()
    }

    protected fun press(label: String) {
        find(label).performTouchInput { longClick() }
        settle()
    }

    protected fun back() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        settle()
    }

    /** Saves everything on the screen as a picture when a folder for them is given: the page, and the windows on top of it. */
    protected fun shoot(name: String) {
        val folder = System.getenv("SCHEMALINE_SHOTS")?.let(::File) ?: return
        settle()
        rule.runOnUiThread {
            val page = rule.activity.window.decorView
            val picture = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(picture)
            for ((view, params) in windows()) {
                if (params.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0) canvas.drawColor(android.graphics.Color.argb(100, 0, 0, 0))
                val middle = params.gravity == Gravity.CENTER
                canvas.save()
                canvas.translate(if (middle) (page.width - view.width) / 2f else params.x.toFloat(), if (middle) (page.height - view.height) / 2f else params.y.toFloat())
                view.draw(canvas)
                canvas.restore()
            }
            File(folder, "$name.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun windows(): List<Pair<View, WindowManager.LayoutParams>> {
        val global = Class.forName("android.view.WindowManagerGlobal")
        val one = global.getMethod("getInstance").invoke(null)
        fun <T> list(name: String) = (global.getDeclaredField(name).apply { isAccessible = true }.get(one) as List<T>).toList()
        return list<View>("mViews").zip(list<WindowManager.LayoutParams>("mParams")).filter { it.first.width > 0 }
    }

    @After fun close() {
        app.scope.cancel()
        // A skipped test has no page, and the tool would wait ten seconds for one.
        if (opened) settle()
        for (link in app.links.values) link.close()
    }

    protected fun noProblem() = assertTrue(shown().toString(), shown().none { it.startsWith("app.schemaline") || "Exception" in it })
}
