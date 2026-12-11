package dev.cameronpak.muser1.gadgetapps

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.AnimationUtils
import android.view.animation.BounceInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.Interpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.AccelerateInterpolator
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView

/**
 * The Android-backed host for the gadget app widget API: handles, widgets, properties, styles,
 * animations, alignment and the events the app asks for with ui_on. Everything runs on the UI
 * thread; the runtime thread reaches it through [GadgetHost.post].
 *
 * Object pixels and shadow/radius/dash values are clamped like the upstream firmware's
 * (4096 object pixels, 64 px effects). Handles are positive; UI_ROOT is 1.
 */
internal class GadgetWidgetHost(
    private val context: Context,
    private val width: Int,
    private val height: Int,
    private val round: Boolean,
    private val safeInset: Int,
    private val budget: GadgetBudget,
    private val dispatch: (type: Int, a: Int, b: Int) -> Unit,
) {
    class FatalException(message: String) : RuntimeException(message)

    private val roots = LinkedHashMap<Int, Widget>()
    private val objects = LinkedHashMap<Int, Widget>()
    private val styles = LinkedHashMap<Int, Style>()
    private var nextHandle = 2

    val view: ViewGroup = AppRoot(context).apply { clipChildren = false }

    private inner class AppRoot(context: Context) : FrameLayout(context) {
        // The gadget screen is the app's whole canvas: opaque black, as on the upstream gadget, so the
        // home screen does not show through an app that paints no background of its own.
        init { setBackgroundColor(android.graphics.Color.BLACK) }
        override fun onDraw(canvas: Canvas) { /* children draw themselves */ }
    }

    // ---- Objects ----

    private inner class Widget(
        val handle: Int,
        val kind: Int,
        var parent: Widget?,
    ) {
        val view: View = makeView(kind)
        val style = Style(kindOfMain = true)
        val partStyles = HashMap<Int, Style>() // selector (PART | STATE) -> style
        var align = Gadget.ALIGN_DEFAULT
        var dx = 0
        var dy = 0
        var events = 0
        var textValue = ""
        var options = listOf<String>()
        var selected = 0
        var longMode = Gadget.LONG_WRAP
        var imageBytes: ByteArray? = null
        var imageBitmap: android.graphics.Bitmap? = null
        var linePoints: FloatArray = FloatArray(0)
        var yInvert = false
        var fittedFont = 0

        val children = mutableListOf<Widget>()
        var deleted = false
        fun mainStyleFor(selector: Int): Style = partStyles.getOrPut(selector) { Style(false) }
    }

    // The Style clamp table has no entry for property 110 (outline has no opacity in the API).
    private inner class Style(val kindOfMain: Boolean) {
        val values = HashMap<Int, Int>()
        operator fun get(prop: Int): Int? = values[prop]
        operator fun set(prop: Int, value: Int) { values[prop] = propValue(prop, value) }

        fun propValue(prop: Int, value: Int): Int = when (prop) {
            Gadget.P_RADIUS -> if (value == Gadget.RADIUS_CIRCLE) value else value.coerceIn(0, 64)
            Gadget.P_SHADOW_WIDTH, Gadget.P_SHADOW_SPREAD, Gadget.P_LINE_DASH_WIDTH, Gadget.P_LINE_DASH_GAP,
            Gadget.P_SHADOW_OFFSET_X, Gadget.P_SHADOW_OFFSET_Y -> value.coerceIn(-64, 64)
            Gadget.P_TEXT_OPA, Gadget.P_BG_OPA, Gadget.P_BORDER_OPA, Gadget.P_LINE_OPA, Gadget.P_ARC_OPA,
            Gadget.P_IMAGE_OPA, Gadget.P_IMAGE_RECOLOR_OPA, Gadget.P_OPA -> value.coerceIn(0, 255)
            Gadget.P_BG_GRAD_DIR -> value.coerceIn(0, 2)
            else -> value
        }
    }

    private fun makeView(kind: Int): View = when (kind) {
        Gadget.W_LABEL -> LabelView(context)
        Gadget.W_BUTTON -> ButtonBox(context)
        Gadget.W_IMAGE -> AppImageView(context)
        Gadget.W_LINE -> LineView(context)
        Gadget.W_ARC -> ArcView(context)
        Gadget.W_BAR -> BarView(context)
        Gadget.W_SLIDER -> SliderView(context)
        Gadget.W_SWITCH -> SwitchView(context)
        Gadget.W_CHECKBOX -> CheckView(context)
        Gadget.W_ROLLER -> RollerView(context)
        Gadget.W_DROPDOWN -> DropdownView(context)
        Gadget.W_TEXTAREA -> TextAreaView(context)
        Gadget.W_KEYBOARD -> KeyboardView(context)
        Gadget.W_SCALE -> ScaleView(context)
        Gadget.W_SPINNER -> SpinnerView(context)
        Gadget.W_CHART -> ChartView(context)
        Gadget.W_TABLE -> TableView(context)
        Gadget.W_CANVAS -> CanvasView(context)
        else -> BoxView(context)
    }

    private open class BoxView(context: Context) : FrameLayout(context)

    private open class LabelView(context: Context) : android.widget.TextView(context) {
        init { gravity = Gravity.CENTER; includeFontPadding = false }
    }

    private open class AppImageView(context: Context) : View(context) {
        var bitmap: android.graphics.Bitmap? = null
        override fun onDraw(canvas: Canvas) {
            val b = bitmap ?: return
            canvas.drawBitmap(b, null, RectF(0f, 0f, width.toFloat(), height.toFloat()), paint)
        }
        companion object { val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG) }
    }

    private open class LineView(context: Context) : View(context) {
        var points: FloatArray = FloatArray(0)
        var yInvert = false
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        override fun onDraw(canvas: Canvas) {
            if (points.size < 4) return
            val h = height.toFloat()
            var i = 0
            while (i + 3 < points.size) {
                val y1 = if (yInvert) h - points[i + 1] else points[i + 1]
                val y2 = if (yInvert) h - points[i + 3] else points[i + 3]
                canvas.drawLine(points[i], y1, points[i + 2], y2, paint)
                i += 2
            }
        }
    }

    private open class SliderView(context: Context) : View(context) {
        var value = 0; var min = 0; var max = 100; var start = 0
        var barMode = Gadget.BAR_NORMAL; var orientation = Gadget.ORIENT_AUTO
        var dragging = false
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        val track = Paint(Paint.ANTI_ALIAS_FLAG)
        val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        var onValue: (() -> Unit)? = null
        override fun onDraw(canvas: Canvas) {
            val vertical = orientation == Gadget.ORIENT_VERTICAL ||
                (orientation == Gadget.ORIENT_AUTO && height > width)
            val range = (max - min).coerceAtLeast(1)
            val fraction = ((value - min).toFloat() / range).coerceIn(0f, 1f)
            if (vertical) {
                val w = width * .4f
                val x = (width - w) / 2
                canvas.drawRoundRect(x, 0f, x + w, height.toFloat(), w / 2, w / 2, track)
                val top = height * (1 - fraction)
                canvas.drawRoundRect(x, top.coerceAtLeast(0f), x + w, height.toFloat(), w / 2, w / 2, fill)
                val ky = height * (1 - fraction)
                canvas.drawCircle(width / 2f, ky.coerceIn(0f, height.toFloat()), w * .8f, knobPaint)
            } else {
                val h = height * .4f
                val y = (height - h) / 2
                canvas.drawRoundRect(0f, y, width.toFloat(), y + h, h / 2, h / 2, track)
                val end = width * fraction
                canvas.drawRoundRect(0f, y, end.coerceAtLeast(0f), y + h, h / 2, h / 2, fill)
                canvas.drawCircle(end.coerceIn(0f, width.toFloat()), height / 2f, h * .8f, knobPaint)
            }
        }
        @android.annotation.SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> dragging = true
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                    val vertical = orientation == Gadget.ORIENT_VERTICAL || (orientation == Gadget.ORIENT_AUTO && height > width)
                    val range = (max - min).coerceAtLeast(1)
                    val old = value
                    value = if (vertical) {
                        (min + (1 - event.y / height.coerceAtLeast(1)) * range).toInt()
                    } else {
                        (min + event.x / width.coerceAtLeast(1) * range).toInt()
                    }.coerceIn(min, max)
                    if (old != value) onValue?.invoke()
                    if (event.actionMasked == MotionEvent.ACTION_UP) dragging = false
                }
            }
            return true
        }
    }

    private open class SwitchView(context: Context) : View(context) {
        var checked = false
        val track = Paint(Paint.ANTI_ALIAS_FLAG)
        val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        var onValue: (() -> Unit)? = null
        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            val r = h / 2
            canvas.drawRoundRect(0f, 0f, w, h, r, r, track)
            val kx = if (checked) w - r else r
            canvas.drawCircle(kx, r, r * .72f, knobPaint)
        }
        override fun performClick(): Boolean { checked = !checked; onValue?.invoke(); return true }
    }

    private open class CheckView(context: Context) : TextView(context) {
        var checked = false
        var onValue: (() -> Unit)? = null
        private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        init { gravity = Gravity.CENTER_VERTICAL; setPadding((resources.displayMetrics.density * 30).toInt(), 0, 0, 0) }
        override fun onDraw(canvas: Canvas) {
            val d = resources.displayMetrics.density
            val box = height * .52f
            val x = d * 7
            val y = (height - box) / 2
            boxPaint.style = Paint.Style.STROKE
            boxPaint.strokeWidth = d * 1.6f
            canvas.drawRoundRect(x, y, x + box, y + box, d * 3, d * 3, boxPaint)
            if (checked) {
                boxPaint.style = Paint.Style.FILL
                canvas.drawRoundRect(x, y, x + box, y + box, d * 3, d * 3, boxPaint)
            }
            super.onDraw(canvas)
        }
        override fun performClick(): Boolean { checked = !checked; onValue?.invoke(); return true }
    }

    private open class ArcView(context: Context) : View(context) {
        var value = 0; var min = 0; var max = 100
        var startAngle = 0f; var endAngle = 360f
        var bgStart = 0f; var bgEnd = 360f
        var arcMode = Gadget.ARC_NORMAL
        var wholeRotation = 0f
        val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        var onValue: (() -> Unit)? = null
        var dragging = false
        override fun onDraw(canvas: Canvas) {
            val stroke = track.strokeWidth
            val half = stroke / 2 + 2
            val rect = RectF(half, half, width - half, height - half)
            val sweep = bgEnd - bgStart
            canvas.save()
            canvas.rotate(wholeRotation, width / 2f, height / 2f)
            canvas.drawArc(rect, bgStart + 270f, sweep, false, track)
            val range = (max - min).coerceAtLeast(1)
            val fraction = ((value - min).toFloat() / range).coerceIn(0f, 1f)
            val fillSweep = sweep * fraction
            val from = if (arcMode == Gadget.ARC_SYMMETRICAL) bgStart + 270f + sweep / 2 - fillSweep / 2 else bgStart + 270f
            canvas.drawArc(rect, from, fillSweep, false, fill)
            canvas.restore()
        }
        @android.annotation.SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!isClickable) return false
            val cx = width / 2f; val cy = height / 2f
            val dx = event.x - cx; val dy = event.y - cy
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> dragging = true
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                    // Angle from 12 o'clock, clockwise.
                    var angle = Math.toDegrees(Math.atan2(dx.toDouble(), -dy.toDouble()))
                    if (angle < 0) angle += 360.0
                    val rel = ((angle - 270f + wholeRotation + 360) % 360) / ((bgEnd - bgStart).coerceAtLeast(1f))
                    val range = (max - min).coerceAtLeast(1)
                    val old = value
                    value = (min + rel * range).toInt().coerceIn(min, max)
                    if (old != value) onValue?.invoke()
                    if (event.actionMasked == MotionEvent.ACTION_UP) dragging = false
                }
            }
            return true
        }
    }

    private open class BarView(context: Context) : View(context) {
        var value = 0; var min = 0; var max = 100; var start = 0
        var barMode = Gadget.BAR_NORMAL
        val track = Paint(Paint.ANTI_ALIAS_FLAG)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            val r = height / 2f
            canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, track)
            val range = (max - min).coerceAtLeast(1)
            val w = width * (((value - min).toFloat() / range).coerceIn(0f, 1f))
            canvas.drawRoundRect(0f, 0f, w, height.toFloat(), r, r, fill)
        }
    }

    private open class RollerView(context: Context) : android.widget.ListView(context) {
        var options: List<String> = emptyList()
        var selected = 0
        var onValue: (() -> Unit)? = null
    }

    private open class DropdownView(context: Context) : android.widget.TextView(context) {
        var options: List<String> = emptyList()
        var selected = 0
        var onValue: (() -> Unit)? = null
        init { gravity = Gravity.CENTER }
    }

    private open class TextAreaView(context: Context) : EditText(context) {
        var onValue: (() -> Unit)? = null
        var onReady: (() -> Unit)? = null
        init {
            background = null
            setSingleLine(false)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { onValue?.invoke() }
            })
        }
    }

    private open class KeyboardView(context: Context) : View(context)

    private open class ScaleView(context: Context) : View(context)

    private open class SpinnerView(context: Context) : View(context) {
        var spinTime = 1000
        var sweep = 90
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        var spinning = true
        private val start = SystemClock.uptimeMillis()
        override fun onDraw(canvas: Canvas) {
            if (!spinning) { drawStatic(canvas); return }
            val now = SystemClock.uptimeMillis()
            val t = (now - start) % spinTime.coerceAtLeast(1) / spinTime.toFloat()
            drawArc(canvas, t * 360f)
            postInvalidateOnAnimation()
        }
        private fun drawStatic(canvas: Canvas) = drawArc(canvas, 0f)
        private fun drawArc(canvas: Canvas, at: Float) {
            val stroke = paint.strokeWidth
            val half = stroke / 2 + 2
            val rect = RectF(half, half, width - half, height - half)
            canvas.drawArc(rect, at, sweep.toFloat(), false, paint)
        }
    }

    private open class ChartView(context: Context) : View(context) {
        var type: Int = Gadget.W_CHART_NONE
        val series = mutableListOf<Series>()
        class Series(val color: Int, val points: ArrayDeque<Int> = ArrayDeque())
    }

    private open class TableView(context: Context) : View(context) {
        var rows = 0; var columns = 0
        val cells = HashMap<Long, String>()
        val widths = HashMap<Int, Int>()
    }

    private open class CanvasView(context: Context) : View(context) {
        var bitmap: android.graphics.Bitmap? = null
        var canvas: android.graphics.Canvas? = null
        var opa = 255
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        fun ensure() {
            if (bitmap == null || bitmap!!.width != width || bitmap!!.height != height) {
                if (width <= 0 || height <= 0) return
                bitmap = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.RGB_565)
                canvas = android.graphics.Canvas(bitmap!!)
            }
        }
        override fun onDraw(canvas: Canvas) {
            val b = bitmap ?: return
            val alpha = opa.coerceIn(0, 255)
            if (alpha == 255) canvas.drawBitmap(b, 0f, 0f, null)
            else canvas.drawBitmap(b, 0f, 0f, Paint().apply { this.alpha = alpha })
        }
    }

    private class ButtonBox(context: Context) : FrameLayout(context) {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG)
        var radius = 8f
        var pressAlpha = 0
        override fun dispatchDraw(canvas: Canvas) {
            canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, fill)
            if (pressAlpha > 0) {
                val overlay = Paint(fill).apply { alpha = pressAlpha }
                canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, overlay)
            }
            super.dispatchDraw(canvas)
        }
    }

    // ---- handle/property plumbing ----

    private fun widget(handle: Int): Widget? = objects[handle]
    private fun rootWidget(): Widget = roots.values.first()

    fun ensureRoot() {
        if (roots.isNotEmpty()) return
        val root = Widget(1, Gadget.W_OBJ, null)
        root.view.layoutParams = LayoutParams(width, height)
        view.addView(root.view)
        roots[1] = root
        objects[1] = root
    }

    private class LayoutParams(width: Int, height: Int) : FrameLayout.LayoutParams(width, height)

    fun create(type: Int, parent: Int): Int {
        if (type !in SUPPORTED_WIDGETS) return Gadget.ERR_UNSUPPORTED
        budget.chargeObject()
        ensureRoot()
        val parentWidget = if (parent == 1) rootWidget() else widget(parent)
            ?: throw FatalException("ui_create: bad parent")
        val handle = nextHandle++
        val widget = Widget(handle, type, parentWidget)
        objects[handle] = widget
        parentWidget.children.add(widget)
        (parentWidget.view as? ViewGroup)?.addView(widget.view, LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        styleWidget(widget, widget.style)
        return handle
    }

    fun delete(handle: Int): Int {
        val widget = widget(handle) ?: return Gadget.ERR_HANDLE
        if (handle == 1) return Gadget.ERR_ARG
        widget.parent?.children?.remove(widget)
        (widget.view.parent as? ViewGroup)?.removeView(widget.view)
        widget.deleted = true
        objects.remove(handle)
        return 0
    }

    fun clean(handle: Int): Int {
        val widget = widget(handle) ?: return Gadget.ERR_HANDLE
        for (child in widget.children.toList()) delete(child.handle)
        return 0
    }

    fun childCount(handle: Int): Int = widget(handle)?.children?.size ?: Gadget.UI_INVALID

    // ---- Properties ----

    fun set(handle: Int, prop: Int, value: Int): Int {
        val widget = widget(handle) ?: return Gadget.ERR_HANDLE
        budget.chargeWrite()
        if (prop >= 100 && prop < 200 || prop >= 200 && prop != Gadget.P_TEXT) {
            // Style properties set through ui_set apply to the main part in the default state.
            if (isStyleProp(prop)) {
                widget.style[prop] = value
                styleWidget(widget, widget.style)
                return 0
            }
        }
        return when (prop) {
            Gadget.P_X, Gadget.P_Y -> { if (prop == Gadget.P_X) widget.dx = value else widget.dy = value; layout(widget); 0 }
            Gadget.P_WIDTH -> { widget.view.layoutParams = LayoutParams(resolveSize(value, parentWidth(widget)), widget.view.layoutParams.height); layout(widget); 0 }
            Gadget.P_HEIGHT -> { widget.view.layoutParams = LayoutParams(widget.view.layoutParams.width, resolveSize(value, parentHeight(widget))); layout(widget); 0 }
            Gadget.P_ALIGN -> { widget.align = value; layout(widget); 0 }
            Gadget.P_HIDDEN -> { widget.view.visibility = if (value != 0) View.GONE else View.VISIBLE; 0 }
            Gadget.P_CLICKABLE -> { widget.view.isClickable = value != 0; widget.view.isFocusable = value != 0; 0 }
            Gadget.P_CHECKED -> { setChecked(widget, value != 0); 0 }
            Gadget.P_DISABLED -> { widget.view.isEnabled = value == 0; 0 }
            Gadget.P_INDEX -> { bringIndex(widget, value); 0 }
            Gadget.P_VALUE -> { setValue(widget, value); 0 }
            Gadget.P_MIN_VALUE -> { setMinValue(widget, value); 0 }
            Gadget.P_MAX_VALUE -> { setMaxValue(widget, value); 0 }
            Gadget.P_START_VALUE -> { (widget.view as? SliderView)?.start = value; (widget.view as? BarView)?.start = value; widget.view.invalidate(); 0 }
            Gadget.P_BAR_MODE -> { (widget.view as? BarView)?.barMode = value; (widget.view as? SliderView)?.barMode = value; 0 }
            Gadget.P_ORIENTATION -> { (widget.view as? SliderView)?.orientation = value; 0 }
            Gadget.P_ARC_MODE -> { (widget.view as? ArcView)?.arcMode = value; widget.view.invalidate(); 0 }
            Gadget.P_START_ANGLE -> { (widget.view as? ArcView)?.startAngle = value.toFloat(); widget.view.invalidate(); 0 }
            Gadget.P_END_ANGLE -> { (widget.view as? ArcView)?.endAngle = value.toFloat(); widget.view.invalidate(); 0 }
            Gadget.P_BG_START_ANGLE -> { (widget.view as? ArcView)?.bgStart = value.toFloat(); widget.view.invalidate(); 0 }
            Gadget.P_BG_END_ANGLE -> { (widget.view as? ArcView)?.bgEnd = value.toFloat(); widget.view.invalidate(); 0 }
            Gadget.P_ROTATION -> { (widget.view as? ArcView)?.wholeRotation = value.toFloat(); 0 }
            Gadget.P_SELECTED -> { widget.selected = value; widget.view.invalidate(); 0 }
            Gadget.P_VISIBLE_ROWS -> { 0 }
            Gadget.P_SPIN_TIME -> { (widget.view as? SpinnerView)?.spinTime = value.coerceAtLeast(100); 0 }
            Gadget.P_ARC_SWEEP -> { (widget.view as? SpinnerView)?.sweep = value.coerceIn(10, 360); 0 }
            Gadget.P_CHART_TYPE -> { (widget.view as? ChartView)?.type = value; 0 }
            Gadget.P_ROW_COUNT -> { (widget.view as? TableView)?.rows = value.coerceAtMost(64); 0 }
            Gadget.P_COLUMN_COUNT -> { (widget.view as? TableView)?.columns = value.coerceAtMost(16); 0 }
            Gadget.P_IMAGE_SCALE, Gadget.P_OFFSET_X, Gadget.P_OFFSET_Y, Gadget.P_INNER_ALIGN -> 0
            Gadget.P_Y_INVERT -> { (widget.view as? LineView)?.yInvert = value != 0; widget.yInvert = value != 0; widget.view.invalidate(); 0 }
            Gadget.P_CURSOR_POS -> { (widget.view as? TextAreaView)?.setSelection(value.coerceAtLeast(0)); 0 }
            Gadget.P_KEYBOARD_MODE, Gadget.P_SCALE_MODE, Gadget.P_TOTAL_TICKS, Gadget.P_MAJOR_TICK_EVERY,
            Gadget.P_LABEL_SHOW, Gadget.P_ANGLE_RANGE, Gadget.P_LIST_DIR, Gadget.P_ONE_LINE,
            Gadget.P_PASSWORD, Gadget.P_MAX_LENGTH, Gadget.P_PLACEHOLDER, Gadget.P_LONG_MODE -> {
                if (prop == Gadget.P_LONG_MODE) widget.longMode = value
                if (prop == Gadget.P_PASSWORD) (widget.view as? TextAreaView)?.transformationMethod = android.text.method.PasswordTransformationMethod.getInstance()
                if (prop == Gadget.P_ONE_LINE) (widget.view as? TextAreaView)?.setSingleLine(value != 0)
                if (prop == Gadget.P_PLACEHOLDER) (widget.view as? TextAreaView)?.hint = null
                0
            }
            Gadget.P_CHILD_COUNT, Gadget.P_SCROLL_X, Gadget.P_SCROLL_Y -> Gadget.ERR_ARG // read-only
            else -> if (isStyleProp(prop)) { widget.style[prop] = value; styleWidget(widget, widget.style); 0 } else Gadget.ERR_ARG
        }
    }

    fun get(handle: Int, prop: Int): Int {
        val widget = widget(handle) ?: return Gadget.UI_INVALID
        return when (prop) {
            Gadget.P_X -> widget.dx
            Gadget.P_Y -> widget.dy
            Gadget.P_WIDTH -> widget.view.layoutParams.width
            Gadget.P_HEIGHT -> widget.view.layoutParams.height
            Gadget.P_ALIGN -> widget.align
            Gadget.P_HIDDEN -> if (widget.view.visibility == View.VISIBLE) 0 else 1
            Gadget.P_CLICKABLE -> if (widget.view.isClickable) 1 else 0
            Gadget.P_CHECKED -> if (isChecked(widget)) 1 else 0
            Gadget.P_DISABLED -> if (widget.view.isEnabled) 0 else 1
            Gadget.P_CHILD_COUNT -> widget.children.size
            Gadget.P_VALUE -> readValue(widget) ?: Gadget.UI_INVALID
            Gadget.P_MIN_VALUE -> readMin(widget) ?: Gadget.UI_INVALID
            Gadget.P_MAX_VALUE -> readMax(widget) ?: Gadget.UI_INVALID
            Gadget.P_SELECTED -> widget.selected
            Gadget.P_TEXT_FONT -> widget.style[Gadget.P_TEXT_FONT] ?: Gadget.FONT_DEFAULT
            Gadget.P_TEXT_COLOR -> widget.style[Gadget.P_TEXT_COLOR] ?: 0xD8D5CC
            else -> widget.style[prop] ?: Gadget.UI_INVALID
        }
    }

    fun setText(handle: Int, prop: Int, text: String): Int {
        val widget = widget(handle) ?: return Gadget.ERR_HANDLE
        if (text.length > 4096) return Gadget.ERR_TOO_LARGE
        when (prop) {
            Gadget.P_TEXT -> {
                widget.textValue = text
                when (widget.view) {
                    is LabelView -> {
                        val label = widget.view as LabelView
                        label.text = text
                        applyFont(widget, label)
                    }
                    is ButtonBox -> (widget.view.getChildAt(0) as? TextView)?.text = text
                    is CheckView -> (widget.view as CheckView).text = text
                    is DropdownView -> (widget.view as DropdownView).text = text
                    is TextAreaView -> { (widget.view as TextAreaView).setText(text); (widget.view as TextAreaView).setSelection(text.length) }
                }
                widget.view.invalidate()
            }
            Gadget.P_OPTIONS -> {
                widget.options = text.split('\n').filter { it.isNotBlank() }
                (widget.view as? DropdownView)?.options = widget.options
                (widget.view as? RollerView)?.options = widget.options
            }
            else -> return Gadget.ERR_ARG
        }
        return 0
    }

    fun getText(handle: Int, prop: Int): String? {
        val w = widget(handle) ?: return null
        return when (prop) {
            Gadget.P_TEXT -> when (val v = w.view) {
                is TextAreaView -> v.text?.toString()
                else -> w.textValue
            }
            else -> null
        }
    }

    private fun hasTextProp(widget: Widget, prop: Int): Boolean =
        widget.kind in setOf(Gadget.W_LABEL, Gadget.W_BUTTON, Gadget.W_CHECKBOX, Gadget.W_DROPDOWN, Gadget.W_TEXTAREA) && prop == Gadget.P_TEXT ||
            widget.kind in setOf(Gadget.W_ROLLER, Gadget.W_DROPDOWN) && prop == Gadget.P_OPTIONS

    // ---- ui_on / events ----

    fun on(handle: Int, events: Int): Int {
        val widget = widget(handle) ?: return Gadget.ERR_HANDLE
        widget.events = events
        wireEvents(widget)
        return 0
    }

    private fun wireEvents(widget: Widget) {
        val v = widget.view
        val events = widget.events
        if (events == 0) { v.setOnClickListener(null); return }
        v.isClickable = true
        when (v) {
            is SwitchView -> v.onValue = { dispatch(Gadget.EV_UI, widget.handle, Gadget.UI_VALUE_CHANGED) }
            is CheckView -> v.onValue = { dispatch(Gadget.EV_UI, widget.handle, Gadget.UI_VALUE_CHANGED) }
            is SliderView -> v.onValue = { dispatch(Gadget.EV_UI, widget.handle, Gadget.UI_VALUE_CHANGED) }
            is ArcView -> v.onValue = { dispatch(Gadget.EV_UI, widget.handle, Gadget.UI_VALUE_CHANGED) }
            is TextAreaView -> {
                v.onValue = { dispatch(Gadget.EV_UI, widget.handle, Gadget.UI_VALUE_CHANGED) }
            }
            else -> v.setOnClickListener { dispatch(Gadget.EV_UI, widget.handle, Gadget.UI_CLICKED) }
        }
    }

    // ---- Touch from the root ----

    /** Touches on the root or a non-clickable object: EV_TOUCH_DOWN/MOVE/UP and gestures. */
    fun onTouch(event: MotionEvent): Boolean {
        ensureRoot()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> dispatch(Gadget.EV_TOUCH_DOWN, event.x.toInt().coerceIn(0, width - 1), event.y.toInt().coerceIn(0, height - 1))
            MotionEvent.ACTION_MOVE -> dispatch(Gadget.EV_TOUCH_MOVE, event.x.toInt().coerceIn(0, width - 1), event.y.toInt().coerceIn(0, height - 1))
            MotionEvent.ACTION_UP -> dispatch(Gadget.EV_TOUCH_UP, event.x.toInt().coerceIn(0, width - 1), event.y.toInt().coerceIn(0, height - 1))
            MotionEvent.ACTION_CANCEL -> dispatch(Gadget.EV_TOUCH_UP, event.x.toInt().coerceIn(0, width - 1), event.y.toInt().coerceIn(0, height - 1))
        }
        // Views under the touch still receive their own events: the app's clickable widgets win.
        return false
    }

    fun onGesture(direction: Int) {
        dispatch(Gadget.EV_GESTURE, direction, 0)
    }

    // ---- Buttons ----

    fun onButton(button: Int, state: Int) {
        dispatch(Gadget.EV_BUTTON, button, state)
    }

    // ---- Alignment and layout ----

    private fun parentWidth(widget: Widget) = (widget.parent?.view?.width ?: width).coerceAtLeast(1)
    private fun parentHeight(widget: Widget) = (widget.parent?.view?.height ?: height).coerceAtLeast(1)

    private fun resolveSize(value: Int, parent: Int): Int = when {
        value == Gadget.SIZE_CONTENT -> ViewGroup.LayoutParams.WRAP_CONTENT
        Gadget.isPct(value) -> parent * Gadget.pctOf(value) / 1000
        else -> value
    }

    private fun layout(widget: Widget) {
        val parent = widget.parent ?: return
        val pw = parentWidth(widget); val ph = parentHeight(widget)
        widget.view.layoutParams = (widget.view.layoutParams as? LayoutParams)?.let { it } ?: LayoutParams(pw, ph)
        parent.view.post { place(widget, pw, ph) }
    }

    private fun place(widget: Widget, pw: Int, ph: Int) {
        val lp = widget.view.layoutParams
        val w = if (lp.width == ViewGroup.LayoutParams.WRAP_CONTENT) widget.view.measuredWidth.takeIf { it > 0 } ?: 0 else lp.width
        val h = if (lp.height == ViewGroup.LayoutParams.WRAP_CONTENT) widget.view.measuredHeight.takeIf { it > 0 } ?: 0 else lp.height
        val x: Int; val y: Int
        when (widget.align) {
            Gadget.ALIGN_CENTER -> { x = (pw - w) / 2 + widget.dx; y = (ph - h) / 2 + widget.dy }
            Gadget.ALIGN_TOP_LEFT -> { x = widget.dx; y = widget.dy }
            Gadget.ALIGN_TOP_MID -> { x = (pw - w) / 2 + widget.dx; y = widget.dy }
            Gadget.ALIGN_TOP_RIGHT -> { x = pw - w - widget.dx; y = widget.dy }
            Gadget.ALIGN_BOTTOM_LEFT -> { x = widget.dx; y = ph - h - widget.dy }
            Gadget.ALIGN_BOTTOM_MID -> { x = (pw - w) / 2 + widget.dx; y = ph - h - widget.dy }
            Gadget.ALIGN_BOTTOM_RIGHT -> { x = pw - w - widget.dx; y = ph - h - widget.dy }
            Gadget.ALIGN_LEFT_MID -> { x = widget.dx; y = (ph - h) / 2 + widget.dy }
            Gadget.ALIGN_RIGHT_MID -> { x = pw - w - widget.dx; y = (ph - h) / 2 + widget.dy }
            else -> { x = widget.dx; y = widget.dy }
        }
        widget.view.translationX = x.toFloat()
        widget.view.translationY = y.toFloat()
    }

    private fun bringIndex(widget: Widget, index: Int) {
        val parent = widget.parent ?: return
        val parentView = parent.view as? ViewGroup ?: return
        if (index < 0) parentView.bringChildToFront(widget.view)
        else {
            // Android draws in child order; rebuild it.
            parentView.removeView(widget.view)
            parentView.addView(widget.view, index.coerceIn(0, parentView.childCount))
        }
    }

    // ---- styles ----

    private fun isStyleProp(prop: Int): Boolean = prop in 100..154

    fun styleCreate(): Int {
        budget.chargeStyle()
        val handle = nextHandle++
        styles[handle] = Style(true)
        return handle
    }

    fun styleSet(style: Int, prop: Int, value: Int): Int {
        val s = styles[style] ?: return Gadget.ERR_HANDLE
        s[prop] = value
        return 0
    }

    fun styleAdd(handle: Int, style: Int, selector: Int): Int {
        val widget = widget(handle) ?: return Gadget.ERR_HANDLE
        val s = styles[style] ?: return Gadget.ERR_HANDLE
        val target = if (selector == 0) widget.style else widget.mainStyleFor(selector)
        for ((prop, value) in s.values) target.values[prop] = value
        styleWidget(widget, widget.style)
        return 0
    }

    fun style(handle: Int, selector: Int, prop: Int, value: Int): Int {
        val widget = widget(handle) ?: return Gadget.ERR_HANDLE
        val target = if (selector == 0) widget.style else widget.mainStyleFor(selector)
        target[prop] = value
        styleWidget(widget, widget.style)
        return 0
    }

    /** The cv_* drawing calls, dispatched on the UI thread. `text` carries cv_text's string. */
    fun canvasCall(handle: Int, name: String, args: LongArray, text: String) {
        val canvasView = canvasView(handle) ?: return
        canvasView.post {
            canvasView.ensure()
            val canvas = canvasView.canvas ?: return@post
            val fill = canvasView.fillPaint
            val textPaint = canvasView.textPaint
            when (name) {
                "cv_fill" -> { canvas.drawColor(args[1].toInt()) }
                "cv_opa" -> canvasView.opa = args[1].toInt().coerceIn(0, 255)
                "cv_rect" -> {
                    fill.style = Paint.Style.FILL
                    fill.color = args[6].toInt()
                    val radius = args[5].toInt().let {
                        if (it == Gadget.RADIUS_CIRCLE) minOf(args[3].toInt(), args[4].toInt()) / 2f else it.toFloat()
                    }
                    canvas.drawRoundRect(args[1].toInt().toFloat(), args[2].toInt().toFloat(),
                        (args[1].toInt() + args[3].toInt()).toFloat(), (args[2].toInt() + args[4].toInt()).toFloat(), radius, radius, fill)
                }
                "cv_rect_style" -> { /* style-driven rect: answered with a plain fill below once styles carry gradients */ }
                "cv_border" -> {
                    fill.style = Paint.Style.STROKE
                    fill.strokeWidth = args[6].toInt().toFloat()
                    fill.color = args[7].toInt()
                    canvas.drawRoundRect(args[1].toInt().toFloat(), args[2].toInt().toFloat(),
                        (args[1].toInt() + args[3].toInt()).toFloat(), (args[2].toInt() + args[4].toInt()).toFloat(), args[5].toInt().toFloat(), args[5].toInt().toFloat(), fill)
                }
                "cv_line" -> {
                    fill.style = Paint.Style.STROKE
                    fill.strokeWidth = args[5].toInt().toFloat()
                    fill.color = args[6].toInt()
                    canvas.drawLine(args[1].toInt().toFloat(), args[2].toInt().toFloat(), args[3].toInt().toFloat(), args[4].toInt().toFloat(), fill)
                }
                "cv_arc" -> {
                    fill.style = Paint.Style.STROKE
                    fill.strokeWidth = args[4].toInt().toFloat()
                    fill.color = args[7].toInt()
                    canvas.drawArc(args[1].toInt() - args[3].toInt().toFloat(), args[2].toInt() - args[3].toInt().toFloat(),
                        args[1].toInt() + args[3].toInt().toFloat(), args[2].toInt() + args[3].toInt().toFloat(),
                        args[5].toInt().toFloat(), args[6].toInt().toFloat(), false, fill)
                }
                "cv_triangle" -> {
                    fill.style = Paint.Style.FILL
                    fill.color = args[7].toInt()
                    val path = Path()
                    path.moveTo(args[1].toInt().toFloat(), args[2].toInt().toFloat())
                    path.lineTo(args[3].toInt().toFloat(), args[4].toInt().toFloat())
                    path.lineTo(args[5].toInt().toFloat(), args[6].toInt().toFloat())
                    path.close()
                    canvas.drawPath(path, fill)
                }
                "cv_text" -> {
                    textPaint.color = args[5].toInt()
                    textPaint.textSize = (when (args[4].toInt()) {
                        Gadget.FONT_48 -> 48f; Gadget.FONT_28 -> 28f; Gadget.FONT_20 -> 20f
                        Gadget.FONT_16 -> 16f; Gadget.FONT_14 -> 14f; else -> 14f
                    }) * context.resources.displayMetrics.density
                    textPaint.textAlign = when (args[6].toInt()) {
                        1 -> Paint.Align.LEFT; 2 -> Paint.Align.CENTER; 3 -> Paint.Align.RIGHT; else -> Paint.Align.LEFT
                    }
                    canvas.drawText(text, args[1].toInt().toFloat(), args[2].toInt().toFloat() + textPaint.textSize, textPaint)
                }
                "cv_pixels" -> { /* raw pixel push: not offered on this build */ }
            }
            canvasView.invalidate()
        }
    }

    private fun styleWidget(widget: Widget, style: Style) {
        val v = widget.view
        val bg = style[Gadget.P_BG_COLOR] ?: when (widget.kind) {
            Gadget.W_BUTTON -> 0x17171C
            else -> Color.TRANSPARENT
        }
        val bgOpa = (style[Gadget.P_BG_OPA] ?: 255).coerceIn(0, 255)
        val radius = (style[Gadget.P_RADIUS] ?: 0).let {
            if (it == Gadget.RADIUS_CIRCLE) minOf(v.width, v.height) / 2f else it.toFloat() * context.resources.displayMetrics.density
        }
        when (v) {
            is ButtonBox -> {
                v.fill.color = applyAlpha(bg, bgOpa)
                v.radius = radius
                v.invalidate()
                (v.getChildAt(0) as? TextView)?.let { label ->
                    applyFont(widget, label)
                    label.setTextColor(applyAlpha(style[Gadget.P_TEXT_COLOR] ?: 0xD8D5CC, style[Gadget.P_TEXT_OPA] ?: 255))
                }
            }
            is BoxView, is AppRoot -> {
                val drawable = android.graphics.drawable.GradientDrawable().apply {
                    setColor(applyAlpha(bg, bgOpa))
                    cornerRadius = radius
                    (style[Gadget.P_BORDER_WIDTH] ?: 0).takeIf { it > 0 }?.let {
                        setStroke(it, applyAlpha(style[Gadget.P_BORDER_COLOR] ?: 0, style[Gadget.P_BORDER_OPA] ?: 255))
                    }
                }
                v.background = drawable
            }
            is LabelView -> {
                v.setTextColor(applyAlpha(style[Gadget.P_TEXT_COLOR] ?: 0xD8D5CC, style[Gadget.P_TEXT_OPA] ?: 255))
                applyFont(widget, v)
            }
            is CheckView -> {
                v.setTextColor(applyAlpha(style[Gadget.P_TEXT_COLOR] ?: 0xD8D5CC, 255))
                applyFont(widget, v)
            }
            is DropdownView -> {
                v.setTextColor(applyAlpha(style[Gadget.P_TEXT_COLOR] ?: 0xD8D5CC, 255))
                applyFont(widget, v)
            }
            is TextAreaView -> {
                v.setTextColor(applyAlpha(style[Gadget.P_TEXT_COLOR] ?: 0xD8D5CC, 255))
                applyFont(widget, v)
            }
            is ArcView -> {
                v.track.color = applyAlpha(style[Gadget.P_ARC_COLOR] ?: 0x23232B, (style[Gadget.P_ARC_OPA] ?: 255))
                v.track.strokeWidth = px(style[Gadget.P_ARC_WIDTH] ?: 10)
                v.fill.color = applyAlpha(indicatorStyle(widget)[Gadget.P_ARC_COLOR] ?: 0x5FA87D, (indicatorStyle(widget)[Gadget.P_ARC_OPA] ?: 255))
                v.fill.strokeWidth = px(indicatorStyle(widget)[Gadget.P_ARC_WIDTH] ?: (style[Gadget.P_ARC_WIDTH] ?: 10))
                if ((indicatorStyle(widget)[Gadget.P_ARC_ROUNDED] ?: 0) == 0) {
                    v.fill.strokeCap = Paint.Cap.BUTT; v.track.strokeCap = Paint.Cap.BUTT
                } else { v.fill.strokeCap = Paint.Cap.ROUND; v.track.strokeCap = Paint.Cap.ROUND }
                v.invalidate()
            }
            is BarView -> {
                v.track.color = applyAlpha(style[Gadget.P_BG_COLOR] ?: 0x23232B, 255)
                v.fill.color = applyAlpha(indicatorStyle(widget)[Gadget.P_BG_COLOR] ?: 0x5FA87D, 255)
                v.invalidate()
            }
            is SliderView -> {
                v.track.color = applyAlpha(style[Gadget.P_BG_COLOR] ?: 0x23232B, 255)
                v.fill.color = applyAlpha(indicatorStyle(widget)[Gadget.P_BG_COLOR] ?: 0x5FA87D, 255)
                v.knobPaint.color = applyAlpha(knobStyle(widget)[Gadget.P_BG_COLOR] ?: 0xD8D5CC, knobStyle(widget)[Gadget.P_BG_OPA] ?: 255)
                v.invalidate()
            }
            is SwitchView -> {
                v.track.color = applyAlpha(if (isChecked(widget)) style[Gadget.P_BG_COLOR] ?: 0x5FA87D else 0x23232B, 255)
                v.knobPaint.color = applyAlpha(knobStyle(widget)[Gadget.P_BG_COLOR] ?: 0xD8D5CC, 255)
                v.invalidate()
            }
            is SpinnerView -> {
                v.paint.color = applyAlpha(indicatorStyle(widget)[Gadget.P_ARC_COLOR] ?: style[Gadget.P_ARC_COLOR] ?: 0x5FA87D, 255)
                v.paint.strokeWidth = px(style[Gadget.P_ARC_WIDTH] ?: 10)
                v.invalidate()
            }
            is LineView -> {
                v.paint.color = applyAlpha(style[Gadget.P_LINE_COLOR] ?: 0x5FA87D, style[Gadget.P_LINE_OPA] ?: 255)
                v.paint.strokeWidth = px(style[Gadget.P_LINE_WIDTH] ?: 2)
                v.invalidate()
            }
            is CanvasView -> { v.invalidate() }
            is AppImageView -> { v.invalidate() }
        }
        v.alpha = ((style[Gadget.P_OPA] ?: 255).coerceIn(0, 255)) / 255f
        (style[Gadget.P_TRANSLATE_X] ?: 0).let { v.translationX = px(it).toFloat() }
        (style[Gadget.P_TRANSLATE_Y] ?: 0).let { v.translationY = px(it).toFloat() }
    }

    private fun mainPartStyle(widget: Widget): Style = widget.mainStyleFor(Gadget.PART_MAIN)
    private fun indicatorStyle(widget: Widget): Style = widget.mainStyleFor(Gadget.PART_INDICATOR)
    private fun knobStyle(widget: Widget): Style = widget.mainStyleFor(Gadget.PART_KNOB)

    private fun applyFont(widget: Widget, view: TextView) {
        val font = widget.style[Gadget.P_TEXT_FONT] ?: widget.fittedFont.takeIf { it != 0 } ?: Gadget.FONT_DEFAULT
        val size = when (font) {
            Gadget.FONT_48 -> 48f
            Gadget.FONT_28 -> 28f
            Gadget.FONT_20 -> 20f
            Gadget.FONT_16 -> 16f
            Gadget.FONT_14 -> 14f
            else -> 14f
        }
        view.textSize = size
        // FONT_48 is digits-only in LVGL; Android falls back gracefully, so any typeface works.
        view.typeface = MuseAppsFonts.face(context, font)
        view.invalidate()
    }

    private fun px(value: Int): Float = value * context.resources.displayMetrics.density

    private fun applyAlpha(color: Int, alpha: Int): Int = Color.argb(
        alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    // ---- values ----

    private fun setChecked(widget: Widget, value: Boolean) {
        (widget.view as? SwitchView)?.checked = value
        (widget.view as? CheckView)?.checked = value
        widget.view.invalidate()
    }

    private fun isChecked(widget: Widget): Boolean = when (val v = widget.view) {
        is SwitchView -> v.checked
        is CheckView -> v.checked
        else -> false
    }

    private fun setValue(widget: Widget, value: Int) {
        when (val v = widget.view) {
            is ArcView -> v.value = value
            is BarView -> v.value = value
            is SliderView -> v.value = value
        }
        widget.view.invalidate()
    }

    private fun setMinValue(widget: Widget, value: Int) {
        when (val v = widget.view) {
            is ArcView -> v.min = value
            is BarView -> v.min = value
            is SliderView -> v.min = value
        }
    }

    private fun setMaxValue(widget: Widget, value: Int) {
        when (val v = widget.view) {
            is ArcView -> v.max = value
            is BarView -> v.max = value
            is SliderView -> v.max = value
        }
    }

    private fun readValue(widget: Widget): Int? = when (val v = widget.view) {
        is ArcView -> v.value
        is BarView -> v.value
        is SliderView -> v.value
        is RollerView -> v.selected
        is DropdownView -> v.selected
        else -> null
    }

    private fun readMin(widget: Widget): Int? = when (val v = widget.view) {
        is ArcView -> v.min
        is BarView -> v.min
        is SliderView -> v.min
        else -> null
    }

    private fun readMax(widget: Widget): Int? = when (val v = widget.view) {
        is ArcView -> v.max
        is BarView -> v.max
        is SliderView -> v.max
        else -> null
    }

    // ---- alignment helpers ----

    fun align(handle: Int, align: Int, dx: Int, dy: Int): Int {
        val widget = widget(handle) ?: return Gadget.ERR_HANDLE
        widget.align = align
        widget.dx = dx
        widget.dy = dy
        layout(widget)
        return 0
    }

    fun alignTo(handle: Int, base: Int, align: Int, dx: Int, dy: Int): Int {
        val widget = widget(handle) ?: return Gadget.ERR_HANDLE
        val baseWidget = if (base == 1) rootWidget() else widget(base) ?: return Gadget.ERR_HANDLE
        // One-time placement relative to base, expressed as a parent-relative offset.
        val bx = baseWidget.view.translationX.toInt()
        val by = baseWidget.view.translationY.toInt()
        val bw = baseWidget.view.width; val bh = baseWidget.view.height
        val x: Int; val y: Int
        when (align) {
            Gadget.ALIGN_CENTER -> { x = bx + (bw) / 2 + dx; y = by + bh / 2 + dy }
            Gadget.ALIGN_OUT_BOTTOM_MID -> { x = bx + (bw - widget.view.width) / 2 + dx; y = by + bh + dy }
            Gadget.ALIGN_TOP_LEFT -> { x = bx + dx; y = by + dy }
            Gadget.ALIGN_TOP_RIGHT -> { x = bx + bw - dx; y = by + dy }
            Gadget.ALIGN_BOTTOM_LEFT -> { x = bx + dx; y = by + bh - dy }
            Gadget.ALIGN_BOTTOM_RIGHT -> { x = bx + bw - dx; y = by + bh - dy }
            else -> { x = bx + dx; y = by + dy }
        }
        widget.align = Gadget.ALIGN_TOP_LEFT
        widget.dx = x; widget.dy = y
        layout(widget)
        return 0
    }

    fun setParent(handle: Int, parent: Int): Int {
        val moving = widget(handle) ?: return Gadget.ERR_HANDLE
        val newParent = if (parent == 1) rootWidget() else widget(parent) ?: return Gadget.ERR_HANDLE
        if (moving == newParent) return Gadget.ERR_ARG
        moving.parent?.children?.remove(moving)
        (moving.view.parent as? ViewGroup)?.removeView(moving.view)
        moving.parent = newParent
        newParent.children.add(moving)
        (newParent.view as? ViewGroup)?.addView(moving.view)
        return 0
    }

    fun scrollable(handle: Int, on: Boolean): Int {
        val widget = widget(handle) ?: return Gadget.ERR_HANDLE
        return 0
    }

    // ---- text measuring and fitting ----

    fun textWidth(font: Int, text: String): Int {
        val paint = Paint()
        applyTypeface(paint, font)
        paint.textSize = fontSize(font) * context.resources.displayMetrics.density
        return paint.measureText(text).toInt()
    }

    fun textHeight(font: Int, width: Int, text: String): Int {
        val paint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG)
        applyTypeface(paint, font)
        paint.textSize = fontSize(font) * context.resources.displayMetrics.density
        val layout = android.text.StaticLayout.Builder
            .obtain(text, 0, text.length, paint, width.coerceAtLeast(1))
            .build()
        return layout.height
    }

    fun span(y: Int, margin: Int): Int {
        if (!round) return (width - 2 * margin).coerceAtLeast(0)
        val r = width / 2.0
        val dy = (y - height / 2.0).coerceAtMost(r - 1)
        val half = kotlin.math.sqrt((r * r - dy * dy).coerceAtLeast(0.0))
        return (2 * (half - margin)).toInt().coerceAtLeast(0)
    }

    fun fitText(handle: Int, fitWidth: Int, font: Int): Int {
        val widget = widget(handle) ?: return Gadget.ERR_HANDLE
        val label = widget.view as? TextView ?: return Gadget.ERR_ARG
        val text = label.text?.toString().orEmpty()
        val d = context.resources.displayMetrics.density
        val order = intArrayOf(Gadget.FONT_20, Gadget.FONT_16, Gadget.FONT_14)
        val start = if (font in order) font else Gadget.FONT_20
        val sizes = listOf(start) + order.filter { it < start }
        var chosen = sizes.last()
        val paint = android.text.TextPaint()
        for (candidate in sizes) {
            applyTypeface(paint, candidate)
            paint.textSize = fontSize(candidate) * d
            if (paint.measureText(text) <= fitWidth) { chosen = candidate; break }
            chosen = candidate
        }
        widget.fittedFont = chosen
        applyTypeface(paint, chosen)
        paint.textSize = fontSize(chosen) * d
        if (paint.measureText(text) > fitWidth) {
            label.ellipsize = android.text.TextUtils.TruncateAt.END
        }
        label.maxLines = 1
        widget.style[Gadget.P_TEXT_FONT] = chosen
        applyFont(widget, label)
        widget.view.layoutParams = LayoutParams(fitWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
        layout(widget)
        return chosen
    }

    private fun fontSize(font: Int): Float = when (font) {
        Gadget.FONT_48 -> 48f; Gadget.FONT_28 -> 28f; Gadget.FONT_20 -> 20f
        Gadget.FONT_16 -> 16f; Gadget.FONT_14 -> 14f; else -> 14f
    }

    private fun applyTypeface(paint: Paint, font: Int) {
        paint.typeface = MuseAppsFonts.face(context, font)
    }

    // ---- animation ----

    fun animate(handle: Int, prop: Int, to: Int, ms: Int, easing: Int): Int {
        val widget = widget(handle) ?: return Gadget.ERR_HANDLE
        val v = widget.view
        val duration = ms.coerceIn(1, 60_000).toLong()
        val interpolator: Interpolator = when (easing and 0xFF) {
            Gadget.EASE_IN -> AccelerateInterpolator()
            Gadget.EASE_OUT -> DecelerateInterpolator()
            Gadget.EASE_IN_OUT -> AccelerateDecelerateInterpolator()
            Gadget.EASE_OVERSHOOT -> OvershootInterpolator(1.2f)
            Gadget.EASE_BOUNCE -> BounceInterpolator()
            Gadget.EASE_STEP -> LinearInterpolator() // steps at the end approximated linearly
            else -> LinearInterpolator()
        }
        val from: Float
        val property: android.util.Property<View, Float> = when (prop) {
            Gadget.P_OPA -> { from = v.alpha; ViewProps.ALPHA }
            Gadget.P_TRANSLATE_X, Gadget.P_X -> { from = v.translationX; ViewProps.TRANSLATION_X }
            Gadget.P_TRANSLATE_Y, Gadget.P_Y -> { from = v.translationY; ViewProps.TRANSLATION_Y }
            Gadget.P_ROTATION -> { from = v.rotation; ViewProps.ROTATION }
            else -> {
                // Value-like properties animate through a callback.
                from = (readValue(widget) ?: 0).toFloat()
                v.animate().setDuration(duration).setInterpolator(interpolator)
                val range = ((readMax(widget) ?: 100) - (readMin(widget) ?: 0)).coerceAtLeast(1)
                val min = readMin(widget) ?: 0
                val animator = android.animation.ValueAnimator.ofFloat(from, to.toFloat()).apply {
                    this.duration = duration
                    this.interpolator = interpolator
                    if (easing and Gadget.ANIM_REPEAT != 0) repeatCount = android.animation.ValueAnimator.INFINITE
                    if (easing and Gadget.ANIM_REPEAT != 0 && easing and Gadget.ANIM_REVERSE != 0) repeatMode = android.animation.ValueAnimator.REVERSE
                    addUpdateListener {
                        setValue(widget, min + (it.animatedValue as Float).toInt().coerceIn(0, range))
                    }
                    addListener(object : android.animation.AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: android.animation.Animator) {
                            widget.animator = null
                            if (widget.events and Gadget.UI_ANIM_DONE != 0) dispatch(Gadget.EV_UI, widget.handle, Gadget.UI_ANIM_DONE)
                        }
                    })
                }
                widget.animator?.cancel()
                widget.animator = animator
                animator.start()
                return 0
            }
        }
        widget.animator?.cancel()
        val animator = android.animation.ValueAnimator.ofFloat(from, to.toFloat()).apply {
            this.duration = duration
            this.interpolator = interpolator
            if (easing and Gadget.ANIM_REPEAT != 0) repeatCount = android.animation.ValueAnimator.INFINITE
            if (easing and Gadget.ANIM_REPEAT != 0 && easing and Gadget.ANIM_REVERSE != 0) repeatMode = android.animation.ValueAnimator.REVERSE
            addUpdateListener { property.set(v, it.animatedValue as Float) }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    widget.animator = null
                    if (widget.events and Gadget.UI_ANIM_DONE != 0) dispatch(Gadget.EV_UI, widget.handle, Gadget.UI_ANIM_DONE)
                }
            })
        }
        widget.animator = animator
        animator.start()
        return 0
    }

    fun animateStop(handle: Int, prop: Int): Int {
        val widget = widget(handle) ?: return Gadget.ERR_HANDLE
        widget.animator?.cancel()
        widget.animator = null
        return 0
    }

    private var Widget.animator: android.animation.ValueAnimator?
        get() = view.getTag(RUNTIME_ANIM_KEY) as? android.animation.ValueAnimator
        set(value) { view.setTag(RUNTIME_ANIM_KEY, value) }

    private object ViewProps {
        val ALPHA = object : android.util.Property<View, Float>(Float::class.java, "alpha") {
            override fun get(view: View): Float = view.alpha
            override fun set(view: View, value: Float) { view.alpha = value }
        }
        val TRANSLATION_X = object : android.util.Property<View, Float>(Float::class.java, "tx") {
            override fun get(view: View): Float = view.translationX
            override fun set(view: View, value: Float) { view.translationX = value }
        }
        val TRANSLATION_Y = object : android.util.Property<View, Float>(Float::class.java, "ty") {
            override fun get(view: View): Float = view.translationY
            override fun set(view: View, value: Float) { view.translationY = value }
        }
        val ROTATION = object : android.util.Property<View, Float>(Float::class.java, "rot") {
            override fun get(view: View): Float = view.rotation
            override fun set(view: View, value: Float) { view.rotation = value }
        }
    }

    // ---- canvas ----

    private fun canvasView(handle: Int): CanvasView? = widget(handle)?.view as? CanvasView

    // ---- keyboard / textareas ----
    // Textareas take direct input on this touch screen.

    companion object {
        private val SUPPORTED_WIDGETS = setOf(
            Gadget.W_OBJ, Gadget.W_LABEL, Gadget.W_BUTTON, Gadget.W_ARC, Gadget.W_BAR,
            Gadget.W_SLIDER, Gadget.W_SWITCH, Gadget.W_CHECKBOX, Gadget.W_ROLLER,
            Gadget.W_DROPDOWN, Gadget.W_TEXTAREA, Gadget.W_KEYBOARD, Gadget.W_SPINNER,
            Gadget.W_CANVAS,
        )
        private const val RUNTIME_ANIM_KEY = -0x4a5aa01
    }
}

/** The Montserrat stand-ins the pinned SDK ships, sized per FONT_. */
internal object MuseAppsFonts {
    fun face(context: Context, font: Int): Typeface = when (font) {
        Gadget.FONT_48 -> Typeface.create("sans-serif", Typeface.NORMAL)
        Gadget.FONT_28, Gadget.FONT_20 -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
        Gadget.FONT_16, Gadget.FONT_14 -> Typeface.create("sans-serif", Typeface.NORMAL)
        else -> Typeface.create("sans-serif", Typeface.NORMAL)
    }
}

/** Per-app budget accounting shared by the widget host and the store. */
internal class GadgetBudget(private val limitBytes: Int) {
    private var used = 0
    var objects = 0; private set
    var styles = 0; private set
    val usedBytes: Int get() = used
    val limit: Int get() = limitBytes

    fun chargeObject() { used += 128; objects++ }
    fun chargeStyle() { used += 64; styles++ }
    fun chargeWrite() { used += 4 }
    fun chargeBytes(n: Int) { used += n }
    fun chargeImage(pixels: Int) { used += pixels * 2 } // RGB565
    fun hasBytes(n: Int) = used + n <= limitBytes
    fun releaseAll() { used = 0; objects = 0; styles = 0 }
}
