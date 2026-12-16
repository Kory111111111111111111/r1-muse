package dev.cameronpak.muser1

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.text.format.DateFormat
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal class CalendarTile(context: Context, private var accent: Int) : TodayTile(context, 56f) {
    private enum class Status { LOADING, READY, UNAVAILABLE, PERMISSION }

    private val canRead get() = BuildConfig.DEMO || CalendarToday.permitted(context)
    private var zone = ZoneId.systemDefault()
    private var date = LocalDate.now(zone)
    private var queryJob: Job? = null
    private var lastRead = 0L
    private var lastRenderedAt = 0L
    private var settingsNeeded = false
    private var status: Status? = null
    private var events = emptyList<DayEvent>()
    private val content = LinearLayout(context).apply { orientation = VERTICAL }
    val agenda = LinearLayout(context).apply {
        orientation = VERTICAL
        visibility = GONE
        setPadding(dp(14), dp(12), dp(14), dp(10))
        background = todayCardBackground(context, fill = MuseTheme.panelHigh)
        addView(todaySectionHeader(context, t("오늘 일정", "今日の予定", "TODAY'S CALENDAR")),
            LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        addView(content, LayoutParams(-1, -2))
    }
    private val expanded get() = agenda.visibility == VISIBLE

    init {
        label.textSize = MuseTheme.Type.TITLE_MEDIUM
        label.typeface = Typeface.create(MuseTheme.mono, Typeface.BOLD)
        label.letterSpacing = .1f
        label.setTextColor(MuseTheme.labelInk(accent))
        setOnClickListener {
            MuseTheme.haptic(this, MuseTheme.Haptic.SELECT)
            agenda.visibility = if (expanded) GONE else VISIBLE
            if (!updateDate()) renderDate()
            if (expanded) {
                reload(showLoading = true)
            } else {
                queryJob?.cancel()
                queryJob = null
            }
        }
        renderDate()
    }

    override fun onShown() {
        updateDate()
        if (expanded) reload(showLoading = true)
        visibleScope?.launch {
            while (isActive) {
                delay(30_000L)
                val changed = updateDate()
                if (expanded && (changed || SystemClock.elapsedRealtime() - lastRead >= 10 * 60_000L)) {
                    reload(showLoading = changed)
                }
            }
        }
    }

    override fun onHidden() {
        queryJob = null
    }

    fun applyTheme(value: Int) {
        accent = value
        label.setTextColor(MuseTheme.labelInk(value))
        if (expanded && status == Status.READY) renderAgenda()
    }

    fun onPermissionResult() {
        val host = context as? Activity ?: return
        settingsNeeded = !canRead && !host.shouldShowRequestPermissionRationale(CalendarToday.PERMISSION)
        if (expanded) reload(showLoading = true)
    }

    private fun updateDate(): Boolean {
        val currentZone = ZoneId.systemDefault()
        val today = LocalDate.now(currentZone)
        if (today == date && currentZone == zone) return false
        zone = currentZone
        date = today
        queryJob?.cancel()
        queryJob = null
        renderDate()
        return true
    }

    private fun renderDate() {
        val locale = resources.configuration.locales[0]
        label.text = date.format(DateTimeFormatter.ofPattern("EEE", locale)).uppercase(locale)
        figure.text = date.format(DateTimeFormatter.ofPattern("d", locale))
        clickLabel = if (expanded) t("일정 닫기", "予定を閉じる", "Hide today's calendar")
        else t("일정 보기", "予定を表示", "Show today's calendar")
        val fullDate = date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale))
        contentDescription = t("일정, $fullDate", "カレンダー、$fullDate", "Calendar, $fullDate")
    }

    private fun reload(showLoading: Boolean) {
        val scope = visibleScope ?: return
        if (queryJob?.isActive == true) return
        lastRead = SystemClock.elapsedRealtime()
        if (!canRead) {
            setAgenda(Status.PERMISSION, refresh = showLoading)
            return
        }
        settingsNeeded = false
        if (showLoading) setAgenda(Status.LOADING)
        val day = date
        val timeZone = zone
        queryJob = scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    CalendarToday.events(context.applicationContext, day, timeZone)
                }
                if (updateDate()) {
                    reload(showLoading = true)
                } else {
                    setAgenda(Status.READY, result)
                }
            } catch (_: Exception) {
                ensureActive()
                setAgenda(if (canRead) Status.UNAVAILABLE else Status.PERMISSION)
            }
        }
    }

    private fun setAgenda(value: Status, data: List<DayEvent> = emptyList(), refresh: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!refresh && value == status && data == events &&
            data.none { it.ended(now) != it.ended(lastRenderedAt) }
        ) return
        status = value
        events = data
        renderAgenda()
    }

    private fun renderAgenda() {
        lastRenderedAt = System.currentTimeMillis()
        content.removeAllViews()
        when (status) {
            Status.PERMISSION -> content.addView(permissionButton(), LayoutParams(-1, -2))
            Status.LOADING -> showStatus(t("일정 불러오는 중…", "予定を読み込み中…", "Loading calendar…"))
            Status.UNAVAILABLE -> showStatus(t("일정을 불러올 수 없음", "予定を取得できません", "Calendar unavailable"))
            Status.READY -> if (events.isEmpty()) {
                showStatus(t("오늘 일정 없음", "今日の予定なし", "No events today"))
            } else {
                val twentyFour = DateFormat.is24HourFormat(context)
                events.forEach { event -> addEvent(event, lastRenderedAt, twentyFour) }
            }
            null -> Unit
        }
    }

    private fun permissionButton() = Button(context).apply {
        isAllCaps = false
        text = if (settingsNeeded) t("일정 권한 설정", "カレンダーの権限設定", "Open calendar permission settings")
        else t("일정 액세스 허용", "カレンダーへのアクセスを許可", "Allow calendar access")
        minimumHeight = dp(48)
        setOnClickListener {
            val host = context as? Activity ?: return@setOnClickListener
            if (settingsNeeded) {
                host.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", host.packageName, null)))
            } else {
                CalendarToday.request(host)
            }
        }
    }

    private fun showStatus(message: String) {
        val view = TextView(context).apply {
            textSize = MuseTheme.Type.BODY_MEDIUM
            setTextColor(MuseTheme.inkMuted)
            accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        }
        content.addView(view, LayoutParams(-1, -2))
        view.text = message
    }

    private fun addEvent(event: DayEvent, now: Long, twentyFour: Boolean) {
        val ended = event.ended(now)
        val row = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        row.addView(TextView(context).apply {
            text = CalendarToday.timeLabel(event, zone, twentyFour, t("종일", "終日", "All day"))
            textSize = MuseTheme.Type.LABEL_MEDIUM
            typeface = Typeface.create(MuseTheme.mono, Typeface.BOLD)
            setTextColor(if (ended) MuseTheme.inkMuted else MuseTheme.labelInk(accent))
            minWidth = dp(72)
            setPaddingRelative(0, 0, dp(8), 0)
        }, LayoutParams(-2, -2))
        row.addView(TextView(context).apply {
            text = event.title
            textSize = MuseTheme.Type.BODY_MEDIUM
            typeface = MuseTheme.sans
            setTextColor(if (ended) MuseTheme.inkMuted else MuseTheme.ink)
        }, LayoutParams(0, -2, 1f))
        content.addView(row, LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
    }

    private fun t(ko: String, ja: String, en: String) = UiText.text(context, ko, ja, en)
}
