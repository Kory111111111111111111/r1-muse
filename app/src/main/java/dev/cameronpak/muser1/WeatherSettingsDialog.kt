package dev.cameronpak.muser1

import android.app.Activity
import android.content.DialogInterface
import android.text.InputFilter
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal class WeatherSettingsDialog(
    private val host: Activity,
    private val onSaved: (placeChanged: Boolean) -> Unit,
    private val onDismiss: (WeatherSettingsDialog) -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val savedPlace = WeatherSettings.place(host)
    private val savedQuery = WeatherSettings.zip(host)
    private val field = EditText(host).apply {
        hint = t("우편번호 또는 도시", "郵便番号または都市", "ZIP code or city")
        setSingleLine()
        setText(savedQuery)
        textSize = MuseTheme.Type.BODY_LARGE
        setTextColor(MuseTheme.ink)
        setHintTextColor(MuseTheme.inkMuted)
        filters = arrayOf(InputFilter.LengthFilter(40))
        imeOptions = EditorInfo.IME_ACTION_DONE
    }
    private val celsius = unitChoice(t("섭씨 °C", "摂氏 °C", "Celsius °C"))
    private val fahrenheit = unitChoice(t("화씨 °F", "華氏 °F", "Fahrenheit °F"))
    private val units = RadioGroup(host).apply {
        orientation = RadioGroup.VERTICAL
        addView(celsius)
        addView(fahrenheit)
        check(if (WeatherSettings.unit(host) == WeatherUnit.FAHRENHEIT) fahrenheit.id else celsius.id)
    }
    private val saveLabel = t("저장", "保存", "Save")
    private val dialog = MuseAlertDialogBuilder(host)
        .setTitle(t("날씨", "天気", "Weather"))
        .setView(ScrollView(host).apply {
            addView(LinearLayout(host).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(8), dp(20), dp(2))
                isFocusableInTouchMode = true
                addView(field)
                addView(units)
                requestFocus()
            })
        })
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(saveLabel, null)
        .apply {
            if (savedPlace != null) {
                setNeutralButton(t("기기 위치 사용", "端末の位置を使用", "Use device location"), null)
            }
        }
        .create()

    fun show() {
        dialog.setOnDismissListener {
            scope.cancel()
            onDismiss(this)
        }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        dialog.show()
        val saveButton = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
        saveButton.setOnClickListener { save() }
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL)?.setOnClickListener { commit("", null) }
        field.setOnEditorActionListener { _, action, _ ->
            if (action != EditorInfo.IME_ACTION_DONE || !saveButton.isEnabled) return@setOnEditorActionListener false
            saveButton.performClick()
            true
        }
    }

    fun dismiss() {
        scope.cancel()
        dialog.dismiss()
    }

    private fun save() {
        val query = field.text.toString().trim()
        when {
            query.isEmpty() -> commit("", null)
            savedPlace != null && query.equals(savedQuery, ignoreCase = true) -> commit(savedQuery, savedPlace)
            else -> {
                field.error = null
                setLookingUp(true)
                scope.launch {
                    val place = WeatherSettings.lookup(host.applicationContext, query)
                    if (!dialog.isShowing) return@launch
                    if (place == null) {
                        setLookingUp(false)
                        field.requestFocus()
                        field.error = t("장소를 찾을 수 없음", "場所を取得できません", "Could not look up that location")
                    } else {
                        commit(query, place)
                    }
                }
            }
        }
    }

    private fun commit(query: String, place: WeatherPlace?) {
        val unit = if (units.checkedRadioButtonId == fahrenheit.id) WeatherUnit.FAHRENHEIT else WeatherUnit.CELSIUS
        WeatherSettings.save(host, unit, query, place)
        dismiss()
        onSaved(place != savedPlace)
    }

    private fun setLookingUp(value: Boolean) {
        field.isEnabled = !value
        celsius.isEnabled = !value
        fahrenheit.isEnabled = !value
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL)?.isEnabled = !value
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).apply {
            isEnabled = !value
            text = if (value) t("검색 중…", "検索中…", "Looking up…") else saveLabel
        }
    }

    private fun unitChoice(label: String) = RadioButton(host).apply {
        id = View.generateViewId()
        text = label
        textSize = MuseTheme.Type.LABEL_LARGE
        minimumHeight = dp(48)
        setTextColor(MuseTheme.ink)
    }

    private fun dp(value: Int) = (value * host.resources.displayMetrics.density).roundToInt()
    private fun t(ko: String, ja: String, en: String) = UiText.text(host, ko, ja, en)
}
