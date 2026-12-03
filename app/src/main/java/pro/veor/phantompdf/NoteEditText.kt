package pro.veor.phantompdf

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.URLSpan
import android.view.MotionEvent
import android.widget.EditText
import android.widget.Toast
import kotlin.math.abs

/** Native editable text retains selection, paste, IME and both scrolling axes. */
class NoteEditText(context: Context) : EditText(context) {
    var changed: (String) -> Unit = {}
    private var updating = false
    private var code = false
    private var foreground = android.graphics.Color.WHITE
    private var muted = android.graphics.Color.GRAY
    private var link = android.graphics.Color.CYAN
    private var dark = true
    private val numberPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private val density = resources.displayMetrics.density
    private fun dp(n: Int) = (n * density).toInt()

    init {
        background = null
        gravity = android.view.Gravity.TOP or android.view.Gravity.START
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        setSingleLine(false)
        setTextSize(16f)
        isVerticalScrollBarEnabled = true
        isHorizontalScrollBarEnabled = true
        setPadding(dp(2), dp(6), dp(2), dp(8))
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (!updating && s != null) {
                    styleText(s)
                    changed(s.toString())
                }
            }
        })
    }

    fun bind(value: String, json: Boolean, fg: Int, secondary: Int, primary: Int, darkTheme: Boolean, onChange: (String) -> Unit) {
        changed = onChange
        val changedMode = code != json
        val changedColors = foreground != fg || muted != secondary || link != primary || dark != darkTheme
        foreground = fg; muted = secondary; link = primary; dark = darkTheme
        if (changedMode) {
            code = json
            val cursor = selectionStart.coerceAtLeast(0)
            typeface = if (code) Typeface.MONOSPACE else Typeface.DEFAULT
            setTextSize(if (code) 13f else 16f)
            setHorizontallyScrolling(code)
            setPadding(dp(if (code) 44 else 2), dp(8), dp(6), dp(8))
            // Keep IME and cursor while switching between ordinary text and JSON.
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                (if (code) InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS else InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
            typeface = if (code) Typeface.MONOSPACE else Typeface.DEFAULT
            setSelection(cursor.coerceAtMost(length()))
            requestLayout()
        }
        setTextColor(foreground)
        setHintTextColor(muted)
        setLinkTextColor(link)
        hint = if (code) "" else "Текст заметки…"
        if (text.toString() != value) {
            updating = true
            val cursor = selectionStart.coerceAtLeast(0)
            setText(value)
            setSelection(cursor.coerceAtMost(length()))
            updating = false
            styleText(text)
        } else if (changedMode || changedColors) styleText(text)
    }

    private fun nextNonWhitespace(s: CharSequence, start: Int): Char? {
        var i = start
        while (i < s.length && s[i].isWhitespace()) i++
        return s.getOrNull(i)
    }

    private fun styleText(s: Editable) {
        s.getSpans(0, s.length, ForegroundColorSpan::class.java).forEach(s::removeSpan)
        s.getSpans(0, s.length, URLSpan::class.java).forEach(s::removeSpan)
        if (code) {
            val tokens = Regex(""""(?:\\.|[^"\\])*"(?=\s*:)|"(?:\\.|[^"\\])*"|-?\b\d+(?:\.\d+)?(?:[eE][+-]?\d+)?|\b(?:true|false|null)\b""")
            tokens.findAll(s).forEach { match ->
                val token = match.value
                val color = when {
                    token.startsWith('"') && token.endsWith("\"") && nextNonWhitespace(s, match.range.last + 1) == ':' -> if (dark) 0xFF91BAF1.toInt() else 0xFF215A9A.toInt()
                    token.startsWith('"') -> if (dark) 0xFFA9D18E.toInt() else 0xFF366B27.toInt()
                    token in setOf("true", "false", "null") -> if (dark) 0xFFD5A5EE.toInt() else 0xFF8540A7.toInt()
                    else -> if (dark) 0xFFF2B77C.toInt() else 0xFF9B4E0B.toInt()
                }
                s.setSpan(ForegroundColorSpan(color), match.range.first, match.range.last + 1, 33)
            }
        } else {
            android.util.Patterns.WEB_URL.matcher(s).let { matcher ->
                while (matcher.find()) {
                    val candidate = matcher.group() ?: continue
                    val url = if (candidate.startsWith("https://", true) || candidate.startsWith("http://", true)) candidate else "https://$candidate"
                    s.setSpan(URLSpan(url), matcher.start(), matcher.end(), 33)
                }
            }
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!code) return
        val l = layout ?: return
        numberPaint.color = muted
        numberPaint.textSize = textSize
        numberPaint.typeface = Typeface.MONOSPACE
        numberPaint.textAlign = Paint.Align.RIGHT
        val top = scrollY
        val bottom = top + height
        val first = l.getLineForVertical((top - totalPaddingTop).coerceAtLeast(0))
        val last = l.getLineForVertical((bottom - totalPaddingTop).coerceAtLeast(0))
        for (line in first..last) {
            val x = (scrollX + paddingLeft - dp(9)).toFloat()
            val y = (totalPaddingTop + l.getLineBaseline(line)).toFloat()
            canvas.drawText((line + 1).toString(), x, y, numberPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            downX = event.x; downY = event.y; downTime = event.eventTime
        }
        if (!code && event.actionMasked == MotionEvent.ACTION_UP &&
            abs(event.x - downX) < dp(7) && abs(event.y - downY) < dp(7) &&
            event.eventTime - downTime < 450) {
            val offset = getOffsetForPosition(event.x, event.y)
            val l = layout
            if (l != null && offset in 0 until length()) {
                val line = l.getLineForOffset(offset)
                val x = event.x + scrollX - totalPaddingLeft
                if (x >= l.getLineLeft(line) && x <= l.getLineRight(line)) {
                    val span = text.getSpans(offset, offset, URLSpan::class.java).firstOrNull()
                    if (span != null) {
                        // Only browser-safe schemes, never arbitrary intents.
                        val uri = Uri.parse(span.url)
                        if (uri.scheme in setOf("http", "https")) {
                            val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                            super.onTouchEvent(cancel); cancel.recycle()
                            try { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                            catch (_: Exception) { Toast.makeText(context, "Не удалось открыть ссылку", Toast.LENGTH_SHORT).show() }
                            return true
                        }
                    }
                }
            }
        }
        return super.onTouchEvent(event)
    }
}
