package dev.cameronpak.muser1

import android.app.Activity
import android.content.Context
import android.util.TypedValue
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal class WeatherTile(context: Context) : TodayTile(context, 52f) {
    private var reading: ClockWeather.Reading? = null
    private var refreshJob: Job? = null
    private var settings: WeatherSettingsDialog? = null
    private val canLoad: Boolean
        get() = BuildConfig.DEMO || WeatherSettings.place(context) != null || ClockWeather.permitted(context)

    init {
        label.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 24f)
        setOnClickListener {
            MuseTheme.haptic(this, MuseTheme.Haptic.TAP)
            if (canLoad) reload(force = true) else (context as? Activity)?.let(ClockWeather::request)
        }
        setOnLongClickListener {
            MuseTheme.haptic(this, MuseTheme.Haptic.CONFIRM)
            openSettings()
        }
        render()
    }

    fun dismissDialogs(): Boolean {
        val current = settings ?: return false
        settings = null
        current.dismiss()
        return true
    }

    override fun onShown() {
        reload()
        visibleScope?.launch {
            while (isActive) {
                delay(10 * 60_000L)
                reload()
            }
        }
    }

    override fun onHidden() {
        refreshJob = null
        settings?.dismiss()
        settings = null
    }

    fun onPermissionResult() = reload()

    private fun reload(force: Boolean = false) {
        val scope = visibleScope ?: return
        if (!canLoad) {
            refreshJob?.cancel()
            reading = null
            render()
            return
        }
        if (refreshJob?.isActive == true) return
        refreshJob = scope.launch {
            render(loading = true)
            reading = try {
                ClockWeather.load(context.applicationContext, force)
            } catch (_: Exception) {
                ensureActive()
                null
            }
            render()
        }
    }

    private fun openSettings(): Boolean {
        val host = context as? Activity ?: return false
        if (visibleScope == null || host.isFinishing || host.isDestroyed || settings != null) return false
        settings = WeatherSettingsDialog(host, onSaved = { placeChanged ->
            if (placeChanged) {
                refreshJob?.cancel()
                refreshJob = null
                reading = null
            }
            render()
            if (placeChanged || reading == null) reload(force = placeChanged)
        }, onDismiss = { closed ->
            if (settings === closed) settings = null
        }).also { it.show() }
        return true
    }

    private fun render(loading: Boolean = false) {
        val current = reading
        val unit = WeatherSettings.unit(context)
        val icon = current?.let { ClockWeather.icon(it.code, it.isDay) } ?: "🌡️"
        if (label.text != icon) label.text = icon
        val degrees = current?.let {
            WeatherSettings.show(it.celsius.takeIf(Double::isFinite) ?: it.temperature.toDouble(), unit)
        }
        val temperatureText = degrees?.let { "$it${unit.symbol}" } ?: "–"
        if (figure.text != temperatureText) figure.text = temperatureText
        clickLabel = if (canLoad) {
            UiText.text(context, "날씨 새로고침", "天気を更新", "Refresh weather")
        } else {
            UiText.text(context, "날씨 위치 권한 허용", "天気の位置情報を許可", "Allow location for weather")
        }
        longClickLabel = UiText.text(context, "날씨 설정", "天気の設定", "Weather settings")
        contentDescription = if (current != null && degrees != null) {
            val temperature = when (unit) {
                WeatherUnit.CELSIUS -> UiText.text(context, "섭씨 $degrees 도", "摂氏 $degrees 度", "$degrees degrees Celsius")
                WeatherUnit.FAHRENHEIT -> UiText.text(context, "화씨 $degrees 도", "華氏 $degrees 度", "$degrees degrees Fahrenheit")
            }
            "${ClockWeather.description(context, current.code)}, $temperature"
        } else if (loading) {
            UiText.text(context, "날씨 불러오는 중", "天気を読み込み中", "Loading weather")
        } else {
            UiText.text(context, "날씨 정보 없음", "天気情報なし", "Weather unavailable")
        }
    }
}
