package app.schemaline.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import app.schemaline.R
import app.schemaline.data.Settings
import app.schemaline.data.Thing
import app.schemaline.sql.FUNCTIONS
import app.schemaline.sql.KEYWORDS
import app.schemaline.sql.Names
import app.schemaline.sql.Offer
import app.schemaline.sql.SOFT_WORDS
import app.schemaline.sql.Sort
import app.schemaline.sql.TYPES
import app.schemaline.sql.Token
import app.schemaline.sql.lex
import app.schemaline.sql.offers
import app.schemaline.sql.placeAt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * A script that is being written. The field for it is an EditText, which stays fast with long scripts. It is kept
 * while other pages are shown, and with it what can be undone.
 */
class SqlState(text: String, private val onChange: () -> Unit = {}) {
    var text by mutableStateOf(text)
        private set
    var start by mutableIntStateOf(0)
        private set
    var end by mutableIntStateOf(0)
        private set
    internal var view: SqlEdit? = null
    val selected get() = text.substring(minOf(start, text.length), minOf(end, text.length))

    internal fun changed(text: String) {
        if (text == this.text) return
        this.text = text
        onChange()
    }

    internal fun moved(start: Int, end: Int) {
        this.start = minOf(start, end)
        this.end = maxOf(start, end)
    }

    /** Puts [new] in place of a part of the text and selects [select] of it, or goes behind it. */
    fun replace(from: Int, to: Int, new: String, select: IntRange? = null) {
        val view = view
        if (view == null) changed(text.replaceRange(from, to, new)) else view.text.replace(from, to, new)
        val at = if (select == null) from + new.length..<from + new.length else from + select.first..<from + select.last + 1
        view?.setSelection(at.first, at.last + 1)
        moved(at.first, at.last + 1)
    }

    fun insert(new: String) = replace(start, end, new)

    /** Puts a pair around the selection. */
    fun wrap(open: String, close: String) {
        val inside = selected
        replace(start, end, open + inside + close, open.length..<open.length + inside.length)
    }

    fun undo() { view?.onTextContextMenuItem(android.R.id.undo) }
    fun redo() { view?.onTextContextMenuItem(android.R.id.redo) }

    /** Marks a line, which counts from 0. */
    fun goTo(line: Int) {
        var from = 0
        repeat(line) { from = text.indexOf('\n', from).let { if (it < 0) return@repeat else it + 1 } }
        val to = text.indexOf('\n', from).let { if (it < 0) text.length else it }
        moved(from, to)
        view?.let {
            it.requestFocus()
            it.setSelection(from, to)
        }
    }
}

private class Ink(color: Int) : ForegroundColorSpan(color)

/** How many lines above and below the visible ones get their colours at once. */
private const val AHEAD = 80

@SuppressLint("ViewConstructor", "AppCompatCustomView")
internal class SqlEdit(context: Context, private val state: SqlState, private val readOnly: Boolean) : EditText(context) {
    var inks: Inks? = null
    var onRun: () -> Unit = {}
    var numbers = true
        set(value) {
            if (field == value) return
            field = value
            makeRoom()
        }
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.RIGHT; typeface = Typeface.MONOSPACE }
    private var tokens = emptyList<Token>()
    private var starts = intArrayOf(0)
    private var painted = 0..-1
    private val space = (12 * resources.displayMetrics.density).toInt()

    init {
        background = null
        gravity = Gravity.TOP or Gravity.START
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        // The kind of input above keeps the keyboard from correcting SQL, but it also looks like a password.
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        typeface = Typeface.MONOSPACE
        isVerticalScrollBarEnabled = true
        if (readOnly) {
            keyListener = null
            setTextIsSelectable(true)
        }
        setText(state.text)
        setSelection(minOf(state.start, length()), minOf(state.end, length()))
        addTextChangedListener(object : TextWatcher {
            private var line = -1
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
                line = if (before == 0 && count == 1 && s[start] == '\n') start else -1
            }
            override fun afterTextChanged(s: Editable) {
                // A new line starts where the one above does.
                if (line >= 0) {
                    val from = s.lastIndexOf('\n', line - 1) + 1
                    val indent = s.substring(from, line).takeWhile { it == ' ' || it == '\t' }
                    val at = line + 1
                    line = -1
                    if (indent.isNotEmpty() && selectionStart == at) return s.insert(at, indent).let { }
                }
                state.changed(s.toString())
                read()
                paint()
            }
        })
        read()
    }

    /** Finds the words and the lines. */
    private fun read() {
        val sql = state.text
        tokens = lex(sql)
        starts = IntArray(sql.count { it == '\n' } + 1)
        var line = 0
        for (i in sql.indices) if (sql[i] == '\n') starts[++line] = i + 1
        makeRoom()
    }

    /** Makes room for the line numbers. */
    fun makeRoom() {
        val left = if (numbers) (pen.apply { textSize = this@SqlEdit.textSize * 0.8f }.measureText("0".repeat(maxOf(2, "${starts.size}".length)))).toInt() + space * 2 else space
        if (paddingLeft != left) setPadding(left, space, space, space)
    }

    /** Colours what is in sight and a little more. */
    fun paint(force: Boolean = true) {
        val inks = inks ?: return
        val layout = layout ?: return
        val first = layout.getLineStart(maxOf(0, layout.getLineForVertical(scrollY) - AHEAD))
        val last = layout.getLineEnd(minOf(layout.lineCount - 1, layout.getLineForVertical(scrollY + (if (height > 0) height else 4000)) + AHEAD))
        if (!force && layout.getLineStart(layout.getLineForVertical(scrollY)) >= painted.first && layout.getLineEnd(layout.getLineForVertical(scrollY + height)) <= painted.last) return
        painted = first..last
        val text = text
        // Every change of a colour takes time, so those that are right already stay.
        val old = HashMap<Int, Ink>()
        for (span in text.getSpans(0, text.length, Ink::class.java)) old.put(text.getSpanStart(span), span)?.let(text::removeSpan)
        for (token in tokens) {
            if (token.end <= first) continue
            if (token.start >= last) break
            val color = color(token, text, inks) ?: continue
            val there = old[token.start]
            if (there?.foregroundColor == color && text.getSpanEnd(there) == token.end) old.remove(token.start)
            else text.setSpan(Ink(color), token.start, token.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        old.values.forEach(text::removeSpan)
    }

    /**
     * With lines that run on sideways, Android lays the whole text out again whenever it measures, which is at every
     * key. In a long script that takes a second. Whatever needs a new layout has already thrown the old one away.
     */
    override fun onMeasure(width: Int, height: Int) {
        val fixed = MeasureSpec.getMode(width) == MeasureSpec.EXACTLY && MeasureSpec.getMode(height) == MeasureSpec.EXACTLY
        if (layout != null && fixed && MeasureSpec.getSize(width) == measuredWidth) setMeasuredDimension(measuredWidth, MeasureSpec.getSize(height)) else super.onMeasure(width, height)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (!changed) return
        paint()
        // The keyboard has opened over the line that is being written.
        if (isFocused) bringPointIntoView(selectionEnd)
    }

    override fun onScrollChanged(x: Int, y: Int, oldX: Int, oldY: Int) {
        super.onScrollChanged(x, y, oldX, oldY)
        if (y != oldY) paint(force = false)
    }

    // Called by the constructor of the parent, too, when there is no state yet.
    @Suppress("SENSELESS_COMPARISON")
    override fun onSelectionChanged(start: Int, end: Int) {
        super.onSelectionChanged(start, end)
        if (state != null) state.moved(start, end)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val layout = layout ?: return
        val inks = inks ?: return
        if (!numbers) return
        pen.textSize = textSize * 0.8f
        pen.color = inks.comment.toArgb()
        val from = layout.getLineForVertical(scrollY)
        val to = layout.getLineForVertical(scrollY + height)
        var number = starts.binarySearch(layout.getLineStart(from)).let { if (it < 0) -it - 2 else it }
        // The numbers stay at the edge while the text moves sideways under them.
        canvas.save()
        canvas.clipRect(scrollX, scrollY, scrollX + paddingLeft - space / 2, scrollY + height)
        canvas.drawColor(inks.bar.toArgb())
        for (line in from..to) {
            val start = layout.getLineStart(line)
            if (starts.getOrNull(number) != start) {
                if ((starts.getOrNull(number) ?: Int.MAX_VALUE) < start) number++
                if (starts.getOrNull(number) != start) continue
            }
            canvas.drawText("${++number}", scrollX + paddingLeft - space.toFloat(), layout.getLineBaseline(line) + paddingTop.toFloat(), pen)
        }
        canvas.restore()
    }

    override fun onKeyDown(code: Int, event: KeyEvent): Boolean = when {
        code == KeyEvent.KEYCODE_F5 || code == KeyEvent.KEYCODE_ENTER && event.isCtrlPressed -> true.also { onRun() }
        code == KeyEvent.KEYCODE_TAB && event.hasNoModifiers() && !readOnly -> true.also { state.insert("    ") }
        else -> super.onKeyDown(code, event)
    }

    /** On a page that scrolls, the finger moves a text that is longer than its field, and the page beside it. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN && (canScrollVertically(1) || canScrollVertically(-1))) parent?.requestDisallowInterceptTouchEvent(true)
        return super.onTouchEvent(event)
    }
}

private fun color(token: Token, sql: CharSequence, inks: Inks): Int? = when (token.sort) {
    Sort.COMMENT -> inks.comment
    Sort.TEXT -> inks.text
    Sort.NUMBER -> inks.number
    Sort.VARIABLE -> inks.variable
    Sort.WORD -> token.text(sql).uppercase().let {
        // A name after a dot is a name, whatever it looks like.
        when {
            token.start > 0 && sql[token.start - 1] == '.' -> null
            it in FUNCTIONS && sql.getOrNull(token.end) == '(' || it in TYPES -> inks.function
            it in KEYWORDS || it in SOFT_WORDS -> inks.keyword
            else -> null
        }
    }
    else -> null
}?.toArgb()

/** The text of a script with its colours, for places where it is only read. */
@Composable
fun coloured(sql: String): androidx.compose.ui.text.AnnotatedString {
    val inks = LocalInks.current
    return remember(sql, inks) {
        androidx.compose.ui.text.buildAnnotatedString {
            append(sql)
            for (token in lex(sql)) color(token, sql, inks)?.let { addStyle(androidx.compose.ui.text.SpanStyle(androidx.compose.ui.graphics.Color(it)), token.start, token.end) }
        }
    }
}

/** The field for a script. */
@Composable
fun SqlField(state: SqlState, settings: Settings, label: String, modifier: Modifier = Modifier, numbers: Boolean = true, readOnly: Boolean = false, onRun: () -> Unit = {}) {
    val inks = LocalInks.current
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val size = with(LocalDensity.current) { settings.size.sp.toPx() }
    DisposableEffect(state) { onDispose { if ((context as? Activity)?.isFinishing != false) state.view = null } }
    AndroidView(
        {
            val kept = state.view?.takeIf { v -> v.context === it }
            (kept?.parent as? ViewGroup)?.removeView(kept)
            kept ?: SqlEdit(it, state, readOnly).also { v ->
                // Not as wide as its text, or Android measures at every key and scrolls only after it has drawn the cursor.
                // Only a field with line numbers fills a page; the others grow with their lines.
                v.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, if (numbers) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT)
                state.view = v
            }
        },
        // A field that grows leaves half of the window to the page, or no finger could move that any more.
        if (numbers) modifier else modifier.heightIn(max = LocalWindowInfo.current.containerDpSize.height / 2),
    ) { view ->
        view.numbers = numbers
        view.onRun = onRun
        if (view.hint != label) view.hint = label // it, too, throws the layout away
        view.setHintTextColor(colors.onSurfaceVariant.toArgb())
        view.setTextColor(colors.onSurface.toArgb())
        view.highlightColor = inks.marked.toArgb()
        if (view.textSize != size) {
            view.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
            view.makeRoom()
        }
        view.setHorizontallyScrolling(!settings.wrap)
        view.inks = inks
        view.paint()
    }
}

private class Key(val label: String, val spoken: Int? = null, val press: (SqlState) -> Unit)

private fun key(text: String) = Key(text) { it.insert(text) }
private val KEYS = listOf(
    Key("⇥", R.string.key_tab) { it.insert("    ") }, key("*"), key(","), key("."), Key("( )", R.string.key_brackets) { it.wrap("(", ")") }, Key("' '", R.string.key_quotes) { it.wrap("'", "'") },
    key("="), key("<"), key(">"), key("_"), Key("[ ]", R.string.key_square) { it.wrap("[", "]") }, key("@"), key("%"), key("#"), key(";"), key("-"), key("+"), key("/"), Key("--", R.string.key_comment) { it.insert("-- ") },
    Key("↶", R.string.undo) { it.undo() }, Key("↷", R.string.redo) { it.redo() },
)

/** What helps with typing, right above the keyboard: suggestions, and the signs that SQL needs all the time. */
@Composable
fun Typing(state: SqlState, names: Names?, columns: Map<Int, List<Thing>>, onWant: (Thing) -> Unit, modifier: Modifier = Modifier) = Column(modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
    var found by remember { mutableStateOf(0 to emptyList<Offer>()) }
    val text = state.text
    val cursor = state.end
    val single = state.start == cursor
    LaunchedEffect(text, cursor, single, names, columns.size) {
        delay(60)
        found = withContext(Dispatchers.Default) {
            val place = if (single && names != null && cursor <= text.length) placeAt(text, cursor) else null
            if (place == null) 0 to emptyList() else place.from to offers(text, place, names!!) { thing -> columns[thing.id].also { if (it == null) onWant(thing) } }
        }
    }
    val (from, offers) = found
    if (offers.isNotEmpty()) LazyRow(contentPadding = PaddingValues(8.dp, 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(offers, { it.text }) { offer ->
            Row(
                Modifier.height(36.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surface).clickable(role = Role.Button) {
                    val space = if (offer.text.last().let { it == '.' || it == '(' }) "" else " "
                    val next = text.getOrNull(cursor)
                    state.replace(from, cursor, offer.text + if (next == null || next == '\n') space else "")
                }.padding(horizontal = 12.dp),
                Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
            ) {
                Text(offer.label, fontFamily = FontFamily.Monospace, maxLines = 1, style = MaterialTheme.typography.bodyMedium)
                if (offer.note.isNotEmpty()) Small(offer.note, maxLines = 1)
            }
        }
    }
    LazyRow(contentPadding = PaddingValues(4.dp, 0.dp)) {
        items(KEYS) { key ->
            val spoken = key.spoken?.let { t(it) }
            Box(
                Modifier.height(44.dp).widthIn(min = 40.dp).clickable(role = Role.Button) { key.press(state) }.then(if (spoken == null) Modifier else Modifier.semantics { contentDescription = spoken }).padding(horizontal = 6.dp),
                Alignment.Center,
            ) { Text(key.label, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.titleMedium) }
        }
    }
}
