package dev.cameronpak.muser1

import android.Manifest
import android.app.AlertDialog
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.TextView
import android.widget.Button
import android.widget.LinearLayout
import dev.cameronpak.muser1.pairing.PairingServer
import dev.cameronpak.muser1.transport.MuseConnection
import dev.cameronpak.muser1.transport.OutsideRouting
import kotlinx.coroutines.*

class MainActivity : MuseActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val store get() = (application as MuseApp).store
    private var pairing: PairingServer? = null
    private var connection: MuseConnection? = null
    private var recorder: VoiceRecorder? = null
    private var sideButtonRecording = false
    private var cappedVoiceNote: ByteArray? = null
    private var connected = false
    private var recording = false
    private var sending = false
        // While a turn is out with Muse, the screen shows the "working" clip (at the laptop).
        set(value) { field = value; if (!value) clearReplyWaiting(); if (::screen.isInitialized) screen.setWorking(value || museBusy) }
    /** True while Muse reports it is working on something. */
    private var museBusy = false
        set(value) { field = value; if (::screen.isInitialized) screen.setWorking(value || sending) }
    private val museBusyEnd = Runnable { museBusy = false }
    private fun museActivity(code: String) {
        screen.removeCallbacks(museBusyEnd)
        museBusy = code == "working"
        if (!museBusy) screen.activityNote = ""
        if (museBusy) { stayAwake(); screen.postDelayed(museBusyEnd, 180_000) } // never stuck at the laptop
    }
    private var waitingJob: Job? = null
    private var waitingStarted = 0L
    private var waitingVoiceAttempted = false
    private var replyStarted = false
    private val replyStreams = mutableMapOf<String, ReplySpeechStream>()
    private val waitingVoiceEnabled get() = getSharedPreferences("reply_options", MODE_PRIVATE).getBoolean("waiting_voice", true)
    private fun displaySpeechLanguage() = when (UiText.language(this)) {
        DisplayLanguage.KO -> "ko"; DisplayLanguage.JA -> "ja"; DisplayLanguage.EN -> "en"; DisplayLanguage.IT -> "it"
    }
    private fun replyLanguage() = if (activeLanguageMode.interpreting) activeLanguageMode.target.code!!
        else if (funModes.mode == "practice") funModes.language.code!! else displaySpeechLanguage() // was always Korean upstream
    private fun resetReplyStream() {
        clearReplyWaiting(); replyStarted = false; replyStreams.clear(); speech.cancelWarmup()
    }
    private fun clearReplyWaiting() { waitingJob?.cancel(); waitingJob = null }
    private fun startReplyWaiting() {
        lastOwnTurnAt = android.os.SystemClock.elapsedRealtime()
        if (!sending || replyStarted) return
        clearReplyWaiting()
        waitingStarted = android.os.SystemClock.elapsedRealtime(); waitingVoiceAttempted = false
        waitingJob = scope.launch {
            var shown = ""
            while (sending && !replyStarted) {
                val elapsed = android.os.SystemClock.elapsedRealtime() - waitingStarted
                val phrase = ReplyWaiting.phrase(ReplyWaiting.topic(activeTurn?.user.orEmpty()), displaySpeechLanguage(), ReplyWaiting.stage(elapsed))
                if (shown != phrase) { shown = phrase; updateStatus(phrase) }
                if (ReplyWaiting.voiceDue(elapsed, waitingVoiceAttempted)) {
                    waitingVoiceAttempted = true
                    if (waitingVoiceEnabled && !quietMode && !replySpeechStopped && !activeLanguageMode.interpreting)
                        speech.playWaiting(displaySpeechLanguage())
                }
                delay(100)
            }
        }
    }
    private var pairingRequested = false
    private var repairPairingRequested = false
    private var pairWhenSeen = false
    private var pairingRefused = false
    private var freshTokenWaiting = false
    private var pairingWindow: Job? = null
    private var pairingWindowsLeft = 0 // A lapsed window reopens instead of dying.
    private var doctorKeymapTested = false // The Setup check's side-button probe ran this session.
    private var turnTimeout: Job? = null
    private var transcriptFetch: Job? = null
    private var controls: android.app.Dialog? = null
    private var clearDialog: AlertDialog? = null
    private var pairingConfirmDialog: AlertDialog? = null
    private var composer: AlertDialog? = null
    private var typedDraft = ""
    /** Text shared from another app, kept until the screen is on and the composer can open. */
    private var pendingShare: String? = null
    private var quickDialog: AlertDialog? = null
    private lateinit var quietButton: android.widget.ImageButton
    private lateinit var quickButton: Button
    private lateinit var cameraButton: android.widget.ImageButton
    private lateinit var keyboardButton: android.widget.ImageButton
    private lateinit var settingsButton: android.widget.ImageButton
    private var settingsDialog:MuseSettingsDialog?=null
    private var returnToSettings=false
    private var voiceMode = 0 // 0 = all replies, 1 = own replies only (unprompted muted), 2 = silent
    private val quietMode get() = voiceMode == 2
    private val unpromptedMuted get() = voiceMode != 0
    private var replySpeechStopped=false
    private var stopControlVisible=false
    private val playbackControls=object:Runnable {
        override fun run(){
            if(foreground!==this@MainActivity)return
            val visible=::speech.isInitialized && speech.hasPlayback
            if(visible!=stopControlVisible)refreshQuickControls()
            if (!recording && !sending && waitingVoiceEnabled && !quietMode && !languageMode.interpreting)
                speech.warmWaiting(displaySpeechLanguage())
            quickButton.postDelayed(this,200)
        }
    }
    private lateinit var clockStatus: Button
    private val clockStatusTicker = object : Runnable {
        override fun run() {
            if (foreground !== this@MainActivity) return
            refreshClockStatus()
            updateDeskClock()
            clockStatus.postDelayed(this, 1000)
        }
    }
    private fun refreshClockStatus() {
        val summary = ClockHomeStatus.text(this)
        clockStatus.visibility = if (summary.isEmpty()) View.GONE else View.VISIBLE
        if (clockStatus.text.toString() != summary) clockStatus.text = summary
        clockStatus.contentDescription = summary + UiText.text(this, " · 알람·타이머 열기", " · アラーム・タイマーを開く", " · Open alarms and timers")
    }
    private var deskClock: DeskClockDialog? = null
    private var charging = false
    private var wasCharging = false
    private var lastHotPill = -1_000_000L
    private var lastLowPill = -1_000_000L
    private var wokeFromStop = true
    private var leftForCamera = false // also set for Android's own settings screens

    // In simple mode the screen dims after a while, then switches off. The Muse connection
    // stays up behind the dark screen (see onStop) so the R1 can still be reached. A message
    // from Muse lights the screen again, and so does the side button.
    private var dimJob: Job? = null
    private var resting = false
    /** True while the screen is off and this activity keeps its Muse connection in the background. */
    private var asleepLink = false
    private var sleepRequested = false
    private var sleepLock: android.os.PowerManager.WakeLock? = null
    /** Wakes the sleeping device now and then to look after the link to Muse: see SleepLink. */
    private val beatAlarm = android.app.AlarmManager.OnAlarmListener { beat() }
    private fun scheduleBeat() {
        val alarms = getSystemService(android.app.AlarmManager::class.java)
        val at = android.os.SystemClock.elapsedRealtime() + SleepLink.BEAT_MS
        // Without leave for exact alarms Android may run it a little late, which the margin in BEAT_MS allows for.
        if (LocalClock.exact(this)) alarms.setExact(android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP, at, "muser1:beat", beatAlarm, null)
        else alarms.set(android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP, at, "muser1:beat", beatAlarm, null)
    }
    private fun cancelBeat() { getSystemService(android.app.AlarmManager::class.java).cancel(beatAlarm) }
    private fun beat() {
        if (!asleepLink) return
        val step = SleepLink.beat(connected, connection != null)
        // Only this long: the device goes back to sleep by itself, whatever becomes of the link.
        sleepLock?.acquire(step.awakeMs)
        if (step.keepAlive) connection?.keepAliveNow()
        if (step.reconnect) { reconnectJob?.cancel(); reconnectJob = null; connect() }
        scheduleBeat()
    }
    private val linkWanted get() = foreground === this || asleepLink
    private val busy get() = recording || sending || museBusy || speech.hasPlayback || inCall
    private fun setBrightness(level: Float) { window.attributes = window.attributes.apply { screenBrightness = level } }
    internal fun stayAwake() {
        if (!simpleMode) return
        resting = false; sleepRequested = false
        setBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (::screen.isInitialized) screen.keepScreenOn = true
        dimJob?.cancel()
        dimJob = scope.launch {
            // Timeout from Settings > Appearance, 2 min by default, 0 for never. Dim first, then off.
            val timeout = getSharedPreferences("gadget_ui", MODE_PRIVATE).getInt("screen_timeout", 120)
            val dimAfter = if (timeout == 0) 45_000L else (timeout * 1000L * 3 / 8).coerceIn(12_000L, 45_000L)
            delay(dimAfter)
            if (busy) { stayAwake(); return@launch }
            resting = true; setBrightness(.02f)
            if (timeout == 0) return@launch
            val charging = getSystemService(android.os.BatteryManager::class.java).isCharging
            delay(if (charging) 10 * 60_000L else timeout * 1000L - dimAfter) // on the charger it stays dim for ten minutes first
            if (busy) stayAwake() else sleepScreen()
        }
    }
    /** Switch the screen off. Without the side-button service, Android's own timeout does it a minute later. */
    private fun sleepScreen() {
        sleepRequested = true
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        screen.keepScreenOn = false
        SideButtonService.instance?.screenOff()
    }
    /** Light the screen for something Muse has to say. */
    @Suppress("DEPRECATION")
    private fun wakeScreen() {
        val power = getSystemService(android.os.PowerManager::class.java)
        if (power.isInteractive) return
        power.newWakeLock(android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP, "muser1:news").acquire(4000)
    }
    /** Side-button tap in simple mode: screen off. The connection is kept; any press wakes it. */
    private var bluetoothPage: BluetoothPage? = null
    private fun bluetooth(): BluetoothPage = bluetoothPage ?: BluetoothPage(this, MuseTheme.accentBright(this), { screen.hideOverlay() },
        { requestPermissions(arrayOf(android.Manifest.permission.BLUETOOTH_CONNECT, android.Manifest.permission.BLUETOOTH_SCAN), 77) },
        { leftForCamera = true; startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) },
        { text -> android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_SHORT).show() }).also { bluetoothPage = it }
    /** The r1 has no home screen of apps: list what is installed and open one. Hold the side button to come back. */
    private fun openApps() {
        // Gadget apps first, then Android's own launchable apps.
        val entries = try {
            gadgetApps.store.list()
        } catch (failure: dev.cameronpak.muser1.gadgetapps.GadgetAppStore.StoreException) {
            screen.flashPill("Gadget app storage is unavailable")
            return
        }
        val gadgetRows = entries.map { entry ->
            SettingsRow("Gadget apps", entry.title.ifBlank { entry.name },
                value = { if (gadgetApps.runningId == entry.id && gadgetApps.isRunning) "running" else "" },
                icon = "apps", kind = RowKind.NAV) {
                val module = gadgetApps.store.load(entry.id)
                if (module == null) { screen.flashPill("That app is missing"); screen.refreshSettings(); return@SettingsRow }
                scope.launch {
                    val started = withContext(Dispatchers.Default) { gadgetApps.runInstalled(module) }
                    screen.refreshSettings()
                    if (started != null) screen.flashPill("${entry.title} running", 2500)
                    else screen.flashPill("Could not start ${entry.title}")
                }
            }
        }
        val apps = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .filter { it.activityInfo.packageName != packageName }.distinctBy { it.activityInfo.packageName }
            .map { it.loadLabel(packageManager).toString() to it.activityInfo.packageName }.sortedBy { it.first.lowercase() }
        screen.showOverlay(SettingsPanel(this, MuseTheme.accentBright(this), {
            val rows = mutableListOf<SettingsRow>()
            rows.addAll(gadgetRows)
            if (gadgetRows.isEmpty()) rows.add(SettingsRow("Gadget apps", "None installed", kind = RowKind.ACTION) {})
            else if (gadgetApps.isRunning) rows.add(SettingsRow("Gadget apps", "Stop running app", icon = "sliders", kind = RowKind.ACTION) {
                gadgetApps.stopFromUi(dev.cameronpak.muser1.gadgetapps.Gadget.STOP_USER); screen.refreshSettings()
            })
            if (apps.isEmpty()) rows.add(SettingsRow("Android", "No apps found", kind = RowKind.ACTION) {}) else
                apps.forEach { (label, name) -> rows.add(SettingsRow("Android", label, kind = RowKind.NAV) {
                    packageManager.getLaunchIntentForPackage(name)?.let { leftForCamera = true; runCatching { startActivity(it) } } }) }
            rows
        }, { screen.hideOverlay() }, "Apps"))
    }
    private fun openBluetooth() { val page = bluetooth(); screen.showOverlay(page.view) { page.stop() }; page.start() }
    private fun screenTimeoutLabel() = when (val s = getSharedPreferences("gadget_ui", MODE_PRIVATE).getInt("screen_timeout", 120)) {
        0 -> "Never"; 30 -> "30 secs"; 60 -> "1 min"; 120 -> "2 mins"; else -> "${s / 60} mins" }
    private var lockJob: Job? = null
    internal fun toggleRest(): Boolean {
        if (!simpleMode) return false
        // As on the Charm, a tap locks. The Muse stands back under a padlock, then the screen goes dark.
        // A tap while the padlock shows unlocks again.
        if (::screen.isInitialized && screen.isLocked) { lockJob?.cancel(); screen.setLocked(false); stayAwake(); return true }
        dimJob?.cancel()
        if (::screen.isInitialized) screen.setLocked(true)
        lockJob?.cancel(); lockJob = scope.launch { delay(5000); sleepScreen() }
        return true
    }
    private var avatarSyncJob: Job? = null
    private var avatarStatus = ""
    private val AVATAR_CHECK_MS = 3 * 60_000L
    private var chargingKnown = false
    private var batteryPercent = 0
    private val funModes by lazy { FunModes(this) }
    private lateinit var funStatus: Button
    private fun funText(ko:String,ja:String,en:String)=UiText.text(this,ko,ja,en)
    private fun refreshFunStatus() {
        if(!::funStatus.isInitialized)return
        funStatus.visibility=if(funModes.mode.isEmpty())View.GONE else View.VISIBLE
        funStatus.text=if(funModes.mode=="practice") funText("회화 연습","会話練習","Practice")+" · "+funModes.language.label+" ▾"
            else funText("보물찾기","宝探し","Treasure hunt")+" · "+huntLabel()+" ▾"
    }
    private fun huntLabel()=arrayOf(
        funText("빨간 물건","赤いもの","Something red"),funText("동그란 물건","丸いもの","Something round"),
        funText("식물","植物","A plant"),funText("책","本","A book"),funText("줄무늬 물건","しま模様のもの","Something striped"))[funModes.mission]
    private fun endFunMode(){funModes.mode="";refreshFunStatus();stopReplySpeech()}
    private fun showHunt() {
        stopContinuous(false);speech.stop();funModes.mode="hunt";refreshFunStatus()
        controls=MuseAlertDialogBuilder(this).setTitle(funText("카메라 보물찾기","カメラ宝探し","Camera treasure hunt"))
            .setMessage(huntLabel()+"\n\n"+funText("주변의 물건을 찍어 Muse에게 확인받으세요. 사진 전송 전 확인할 수 있습니다.","身近なものを撮ってMuseに確認しましょう。送信前に写真を確認できます。","Photograph a nearby object and ask Muse to check it. Review the photo before sending."))
            .setPositiveButton(funText("사진 찍기","撮影","Take photo")){_,_->
                val lang=when(UiText.language(this)){DisplayLanguage.KO->InputLanguage.KOREAN;DisplayLanguage.JA->InputLanguage.JAPANESE;DisplayLanguage.EN->InputLanguage.ENGLISH;DisplayLanguage.IT->InputLanguage.ITALIAN}
                startActivity(Intent(this,CameraActivity::class.java).putExtra("hunt_prompt",FunPrompts.hunt(huntLabel(),lang)).putExtra("hunt_language",lang.name))
            }.setNeutralButton(funText("다른 미션","別のミッション","Another target")){_,_->funModes.mission=(funModes.mission+1)%5;showHunt()}
            .setNegativeButton(funText("종료","終了","End")){_,_->endFunMode()}.show()
    }
    private fun choosePractice() {
        stopContinuous(false);speech.stop()
        controls=MuseAlertDialogBuilder(this).setTitle(funText("연습할 언어","練習する言語","Practice language"))
            .setItems(arrayOf("한국어","日本語","English")){_,which->
                val chosen=arrayOf(InputLanguage.KOREAN,InputLanguage.JAPANESE,InputLanguage.ENGLISH)[which]
                controls=MuseAlertDialogBuilder(this).setTitle(funText("상황 선택 · 연습 시작","場面を選んで開始","Choose a scenario to start"))
                    .setItems(arrayOf(funText("카페 주문","カフェで注文","Order at a cafe"),funText("여행·길 묻기","旅行・道を尋ねる","Travel / directions"),funText("일상 대화","日常会話","Everyday chat"))){_,scene->
                        if(!connected || sending || recording){screen.showNotice(funText("Muse 연결 후 다시 시작해 주세요.","Muse接続後に再開してください。","Connect to Muse before starting."));return@setItems}
                        funModes.language=chosen;funModes.scene=scene;funModes.mode="practice"
                        languageMode=languageMode.copy(interpreting=false);saveLanguageMode();refreshFunStatus()
                        sendTypedMessage(funText("역할극을 시작해 줘.","ロールプレイを始めて。","Let's start the role-play."))
                    }.setNegativeButton(tr("닫기"),null).show()
            }.setNegativeButton(tr("닫기"),null).show()
    }
    private fun showPracticeControls() {
        controls=MuseAlertDialogBuilder(this).setTitle(funText("회화 파트너","会話パートナー","Conversation partner"))
            .setMessage(funText("측면 버튼으로 말하거나 키보드로 답하세요. 짧은 답변과 표현 교정을 받습니다. 발음 평가는 하지 않습니다.","サイドボタンで話すか文字で返答。短い応答と表現の訂正を行います。発音採点はしません。","Use the side button or keyboard to reply. Get brief replies and expression corrections, not pronunciation scores."))
            .setPositiveButton(funText("언어·상황 변경","言語・場面を変更","Change scenario")){_,_->choosePractice()}
            .setNeutralButton(funText("키보드로 답하기","文字で返答","Type reply")){_,_->showComposer()}
            .setNegativeButton(funText("연습 종료","練習終了","End practice")){_,_->endFunMode()}.show()
    }
    private fun practicePayload(text:String)=FunPrompts.practice(funModes.language,funModes.scenarios[funModes.scene],text)
    private var batteryRegistered = false
    private lateinit var networkStatus: NetworkStatusView
    private lateinit var batteryStatus: TextView
    private fun refreshBatteryStatus() {
        if (!::batteryStatus.isInitialized) return
        val state = if (charging) {
            if (batteryPercent == 100) UiText.text(this,"충전 완료","充電完了","Fully charged")
            else UiText.text(this,"충전 중","充電中","Charging")
        } else UiText.text(this,"배터리","バッテリー","Battery")
        batteryStatus.text = "$state · ${batteryPercent}%"
        batteryStatus.contentDescription = UiText.text(this,"배터리","バッテリー","Battery") + " ${batteryPercent}% · $state"
        batteryStatus.setTextColor(if (!charging && batteryPercent <= 20) MuseTheme.accentBright(this) else MuseTheme.inkMuted)
    }
    private var lastInteraction = android.os.SystemClock.elapsedRealtime()
    /** In simple mode only the avatar, the camera and the side button show. The rest of the fork stays hidden. */
    private val simpleMode get() = getSharedPreferences("gadget_ui", MODE_PRIVATE).getBoolean("simple", true)
    /** Replies are spoken in Muse's own voice, on unless switched off in gadget_ui/muse_voice. */
    private val museVoice get() = getSharedPreferences("gadget_ui", MODE_PRIVATE).getBoolean("muse_voice", true)
    /** Whether Android's voice reads a message Muse has no audio for: Settings > Agent > Without Muse's voice. */
    private val systemVoiceFallback get() = getSharedPreferences("gadget_ui", MODE_PRIVATE).getBoolean("system_voice_fallback", true)
    /** How long after a turn here a reply typed elsewhere still counts as a follow-up and is spoken. */
    private fun followUpWindowMinutes() = getSharedPreferences("reply_options", MODE_PRIVATE).getInt("followup_window", 15)
    private fun followUpWindowLabel() = if (followUpWindowMinutes() == 2) "2 mins" else "15 mins"
    private val museVoiceSpoken = mutableSetOf<String>()
    private val deskEnabled get() = !simpleMode && getSharedPreferences("reading", MODE_PRIVATE).getBoolean("desk_clock", true)
    private val batteryReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) {
            charging = intent.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) != 0
            val scale = intent.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            batteryPercent = (intent.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, 0) * 100 / scale).coerceIn(0,100)
            refreshBatteryStatus()
            if(::screen.isInitialized) { if (charging && !wasCharging && chargingKnown) screen.celebrate(); screen.setCharging(charging) }
            wasCharging = charging; chargingKnown = true
            if (::screen.isInitialized && simpleMode) {
                val now = android.os.SystemClock.elapsedRealtime()
                val level = intent.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, 100) * 100 / intent.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
                val tenths = intent.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, 0)
                if (tenths >= 430 && now - lastHotPill > 300_000) { lastHotPill = now; screen.flashPill("Device hot", 6000) }
                else if (!charging && level <= 15 && now - lastLowPill > 600_000) { lastLowPill = now; screen.flashPill("Battery low: $level%", 6000) }
            }
            if (!charging) closeDeskClock()
        }
    }
    private fun closeDeskClock() { deskClock?.dismiss(); deskClock = null; lastInteraction = android.os.SystemClock.elapsedRealtime() }
    private fun openDeskClock() {
        if (deskClock != null || !charging) return
        deskClock = DeskClockDialog(this, { batteryPercent }) { deskClock = null; lastInteraction = android.os.SystemClock.elapsedRealtime() }.also { it.show() }
    }
    private val deskDelayOptions = intArrayOf(10,20,30,60,120,300)
    private val deskDelaySeconds get() = getSharedPreferences("reading", MODE_PRIVATE).getInt("desk_clock_delay_seconds",20).takeIf { it in deskDelayOptions } ?: 20
    private fun deskDelayLabel(seconds:Int):String = if(seconds<60) funText("${seconds}초","${seconds}秒","${seconds} sec") else funText("${seconds/60}분","${seconds/60}分","${seconds/60} min")
    private fun showDeskDelaySettings() {
        controls=MuseAlertDialogBuilder(this).setTitle(funText("시계 전환 대기 시간","時計への切替待ち時間","Clock idle delay"))
            .setSingleChoiceItems(deskDelayOptions.map { deskDelayLabel(it) }.toTypedArray(),deskDelayOptions.indexOf(deskDelaySeconds)){dialog,index->
                getSharedPreferences("reading",MODE_PRIVATE).edit().putInt("desk_clock_delay_seconds",deskDelayOptions[index]).apply()
                lastInteraction=android.os.SystemClock.elapsedRealtime();dialog.dismiss();showDeskClockSettings()
            }.setNegativeButton(tr("닫기"),null).create().also { d->
                d.setOnDismissListener { lastInteraction=android.os.SystemClock.elapsedRealtime() };d.show()
            }
    }
    private fun updateDeskClock() {
        if (deskEnabled && charging && deskClock == null && hasWindowFocus() &&
            android.os.SystemClock.elapsedRealtime() - lastInteraction >= deskDelaySeconds * 1000L &&
            !recording && !sending && !continuous && !speech.hasPlayback &&
            clockDialog == null && controls?.isShowing != true && composer == null && quickDialog == null &&
            clearDialog?.isShowing != true && languageDialog?.isShowing != true && displayLanguagePopup?.isShowing != true) openDeskClock()
    }
    private fun showDeskClockSettings() {
        controls = MuseAlertDialogBuilder(this).setTitle(UiText.text(this,"충전 중 탁상시계","充電中の置き時計","Charging desk clock"))
            .setSingleChoiceItems(arrayOf(
                UiText.text(this,"켜기 · ${deskDelayLabel(deskDelaySeconds)} 후 표시","オン · ${deskDelayLabel(deskDelaySeconds)}後に表示","On · after ${deskDelayLabel(deskDelaySeconds)} idle"),
                UiText.text(this,"끄기","オフ","Off")), if(deskEnabled)0 else 1) { dialog, index ->
                getSharedPreferences("reading",MODE_PRIVATE).edit().putBoolean("desk_clock",index==0).apply()
                lastInteraction=android.os.SystemClock.elapsedRealtime();dialog.dismiss()
            }.setNeutralButton(funText("대기 시간","待ち時間","Idle delay")){_,_->showDeskDelaySettings()}
            .setPositiveButton(UiText.text(this,"지금 보기","今すぐ表示","Show now")){_,_->
                if(charging)openDeskClock() else android.widget.Toast.makeText(this,UiText.text(this,"충전기를 연결해 주세요","充電器を接続してください","Connect a charger first"),android.widget.Toast.LENGTH_SHORT).show()
            }.setNegativeButton(tr("닫기"),null).create().also { d->
                d.setOnDismissListener { lastInteraction=android.os.SystemClock.elapsedRealtime() };d.show()
            }
    }
    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        if(event.actionMasked==android.view.MotionEvent.ACTION_DOWN) lastInteraction=android.os.SystemClock.elapsedRealtime()
        return super.dispatchTouchEvent(event)
    }
    private var transcriptPending = false
    private val history = mutableListOf<ConversationTurn>()
    private var activeTurn: ConversationTurn? = null
    private var historyLoaded = false
    private var historyLoad: Job? = null
    private val hasConversation get() = history.isNotEmpty()
    private val historyStore get() = (application as MuseApp).displayHistory
    private val briefingStore by lazy { BriefingStore(applicationContext) }
    private var latestBriefing: BriefingSnapshot? = null
    private var briefingRequestActive = false
    private var briefingCommandReceived = false
    private val briefingReplyBuffer = StringBuilder()
    private val shake = ShakeDetector()
    private val tumble get() = Tumble.of(getSharedPreferences("gadget_ui", MODE_PRIVATE).getString("tumble", null))
    /** Android's own auto-rotate switch, which the rotation lock turns off. */
    private val systemAutoRotate get() = Settings.System.getInt(contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1
    private val sensors by lazy { getSystemService(SensorManager::class.java) }
    private val shakeListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (simpleMode) {
                // Held upside down, the Muse tumbles over and the screen turns with it, as on the Charm.
                // Shaking no longer clears history, and lying flat changes nothing.
                if (::screen.isInitialized && !recording && tumble.allowed(systemAutoRotate)) {
                    if (event.values[1] < -6.5f) screen.orient(true) else if (event.values[1] > 6.5f) screen.orient(false)
                }
                return
            }
            if (!historyLoaded || !hasConversation || continuous || recording || sending ||
                clearDialog?.isShowing == true || controls?.isShowing == true) {
                shake.reset()
                return
            }
            if (shake.sample(event.timestamp / 1_000_000, event.values[0], event.values[1], event.values[2]))
                confirmClearHistory()
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }
    private val languagePreferences by lazy { getSharedPreferences("language_mode", MODE_PRIVATE) }
    private var languageMode = LanguageMode()
    private var activeLanguageMode = LanguageMode()
    private var localTranscript = false
    private var continuous = false
    private var resumeListening: Job? = null
    private var sendJob: Job? = null
    private lateinit var displayLanguageButton: Button
    private var displayLanguagePopup: android.widget.PopupWindow? = null
    private fun tr(value: String) = UiText.translate(this, value)
    private lateinit var conversationButton: Button
    private lateinit var continuousButton: Button
    private lateinit var modeButton: Button
    private lateinit var inputButton: Button
    private lateinit var targetButton: Button
    private lateinit var swapButton: Button
    private lateinit var languageRow: LinearLayout
    private var languageDialog: AlertDialog? = null
    private var turn = 0L
    private lateinit var speech: SpeechOutput
    private lateinit var screen: MuseScreen
    private lateinit var status: TextView
    private lateinit var message: TextView
    private var backCallback: android.window.OnBackInvokedCallback? = null

    internal fun handleBack(): Boolean {
        displayLanguagePopup?.takeIf { it.isShowing }?.let { it.dismiss(); return true }
        pairingConfirmDialog?.takeIf { it.isShowing }?.let { it.cancel(); return true }
        controls?.takeIf { it.isShowing }?.let { it.dismiss(); return true }
        clearDialog?.takeIf { it.isShowing }?.let { it.dismiss(); return true }
        languageDialog?.takeIf { it.isShowing }?.let { it.dismiss(); return true }
        composer?.takeIf { it.isShowing }?.let { it.dismiss(); return true }
        quickDialog?.takeIf { it.isShowing }?.let { it.dismiss(); return true }
        settingsDialog?.takeIf { it.isShowing }?.let { it.dismiss(); return true }
        clockDialog?.takeIf { it.isShowing }?.let { it.dismiss(); return true }
        deskClock?.takeIf { it.isShowing }?.let { closeDeskClock(); return true }
        if (gadgetApps.isRunning) {
            gadgetApps.stopFromUi(dev.cameronpak.muser1.gadgetapps.Gadget.STOP_USER)
            return true
        }
        return ::screen.isInitialized && screen.handleBack()
    }

    private fun dispatchBack() {
        if (!handleBack() && !simpleMode) {
            if (isTaskRoot) moveTaskToBack(false) else finish()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (!handleBack() && !simpleMode) super.onBackPressed()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (BuildConfig.DEMO) UiText.set(this, DisplayLanguage.entries.firstOrNull { it.name == intent.getStringExtra("demo_language") } ?: DisplayLanguage.EN)
        volumeControlStream = AudioManager.STREAM_MUSIC
        screen = MuseScreen(this, ::beginRecording, ::finishRecording, ::showControls, ::confirmClearHistory)
        screen.simple = simpleMode
        status = screen.status
        message = screen.message
        languageMode = LanguageMode(
            languagePreferences.getBoolean("interpreting", false),
            InputLanguage.entries.firstOrNull { it.name == languagePreferences.getString("input", "AUTO") } ?: InputLanguage.AUTO,
            InputLanguage.entries.firstOrNull { it.name == languagePreferences.getString("target", "JAPANESE") && it != InputLanguage.AUTO } ?: InputLanguage.JAPANESE)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(MuseTheme.background) }
        fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
        fun button(label: String = "", action: () -> Unit) = Button(this).apply {
            text = label; textSize = 12f; isAllCaps = false; minWidth = 0; minimumWidth = 0
            minHeight = 0; minimumHeight = 0; setPadding(dp(6), 0, dp(6), 0)
            elevation = 0f; stateListAnimator = null
            setOnClickListener { if (!recording && !sending && !continuous) { speech.stop(); action() } }
        }
        val modeRow = LinearLayout(this).apply { gravity = android.view.Gravity.CENTER; setPadding(dp(16), 0, dp(16), 0) }
        conversationButton = button("대화") { languageMode = languageMode.copy(interpreting = false); saveLanguageMode() }
        modeButton = button("통역") {
            if(funModes.mode=="practice")endFunMode()
            if (store.elevenLabs() == null) { screen.showNotice("ElevenLabs 등록 후 사용할 수 있습니다."); return@button }
            languageMode = languageMode.copy(interpreting = true); saveLanguageMode()
        }
        continuousButton = button {}
        continuousButton.setOnClickListener { if (continuous) stopContinuous() else startContinuous() }
        modeRow.addView(conversationButton, LinearLayout.LayoutParams(0, -1, 1f))
        modeRow.addView(modeButton, LinearLayout.LayoutParams(0, -1, 1f))
        modeRow.addView(continuousButton, LinearLayout.LayoutParams(0, -1, 1.6f).apply { leftMargin = dp(4) })
        displayLanguageButton = button { showDisplayLanguages() }
        modeRow.addView(displayLanguageButton, LinearLayout.LayoutParams(dp(56), -1).apply { leftMargin = dp(4) })
        languageRow = LinearLayout(this).apply { gravity = android.view.Gravity.CENTER; setPadding(dp(16), 0, dp(16), 0) }
        inputButton = button { chooseLanguage(false) }
        targetButton = button { chooseLanguage(true) }
        swapButton = button {
            if (languageMode.input == InputLanguage.AUTO) screen.showNotice("방향 교환 전 입력 언어를 선택하세요.")
            else { languageMode = languageMode.swapped(); saveLanguageMode() }
        }
        languageRow.addView(inputButton, LinearLayout.LayoutParams(0, -1, 1f))
        languageRow.addView(swapButton, LinearLayout.LayoutParams(dp(48), -1))
        languageRow.addView(targetButton, LinearLayout.LayoutParams(0, -1, 1f))
        batteryStatus = TextView(this).apply {
            textSize = 11f; gravity = android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(16), 0); includeFontPadding = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        val deviceStatusRow=LinearLayout(this).apply { gravity=android.view.Gravity.CENTER_VERTICAL;setPadding(dp(16),0,0,0) }
        networkStatus=NetworkStatusView(this)
        deviceStatusRow.addView(networkStatus,LinearLayout.LayoutParams(dp(120),-1))
        deviceStatusRow.addView(batteryStatus,LinearLayout.LayoutParams(0,-1,1f))
        root.addView(deviceStatusRow, LinearLayout.LayoutParams(-1, dp(20)))
        refreshBatteryStatus()
        root.addView(modeRow, LinearLayout.LayoutParams(-1, dp(48)))
        root.addView(languageRow, LinearLayout.LayoutParams(-1, dp(48)))
        funStatus=button { if(funModes.mode=="practice")showPracticeControls() else showHunt() }.apply {
            textSize=12f; gravity=android.view.Gravity.CENTER
            includeFontPadding=false; maxLines=2
            minHeight=dp(40);minimumHeight=dp(40)
            setPadding(dp(12),dp(6),dp(12),dp(6))
            setTextColor(MuseTheme.ink)
            background=android.graphics.drawable.GradientDrawable().apply {
                cornerRadius=dp(12).toFloat()
                setColor(MuseTheme.panel)
                setStroke(dp(1), MuseTheme.panelStroke)
            }
        }
        funStatus.setOnClickListener { if(!recording) { stopContinuous(false); if(funModes.mode=="practice")showPracticeControls() else showHunt() } }
        root.addView(funStatus,LinearLayout.LayoutParams(-1,-2).apply { leftMargin=dp(16);rightMargin=dp(16);topMargin=dp(2);bottomMargin=dp(2) })
        refreshFunStatus()
        root.addView(screen, LinearLayout.LayoutParams(-1, 0, 1f))
        clockStatus = Button(this).apply {
            textSize = 12f; isAllCaps = false; gravity = android.view.Gravity.CENTER
            minWidth = 0; minimumWidth = 0; minHeight = dp(40); minimumHeight = dp(40)
            setPadding(dp(8), dp(5), dp(8), dp(5))
            elevation = 0f; stateListAnimator = null
            visibility = View.GONE
            setOnClickListener { stopContinuous(false); showClockPanel() }
        }
        root.addView(clockStatus, LinearLayout.LayoutParams(-1, -2).apply {
            leftMargin = dp(16); rightMargin = dp(16); bottomMargin = dp(2)
        })
        paintClockStatus()
        val cameraBar = android.widget.FrameLayout(this)
        cameraButton = android.widget.ImageButton(this).apply {
            setImageResource(R.drawable.ic_camera)
            scaleType = android.widget.ImageView.ScaleType.CENTER
            contentDescription = UiText.text(this@MainActivity, "카메라 열기", "カメラを開く", "Open camera")
            minimumWidth = 0; minimumHeight = 0
            setPadding(0, 0, 0, 0); elevation = 0f; stateListAnimator = null
            setOnClickListener {
                stopContinuous(false); finishRecording(false); speech.stop()
                leftForCamera = true // keep the Muse connection while the camera is open
                startActivity(Intent(this@MainActivity, CameraActivity::class.java))
            }
        }
        cameraBar.addView(cameraButton, android.widget.FrameLayout.LayoutParams(dp(48), dp(48), android.view.Gravity.START).apply { leftMargin = dp(12) })
        paintRoundButton(cameraButton)
        keyboardButton = android.widget.ImageButton(this).apply {
            setImageResource(R.drawable.ic_keyboard)
            contentDescription = UiText.text(this@MainActivity, "글로 대화", "文字で会話", "Type a message")
            setPadding(0, 0, 0, 0); minimumWidth = 0; minimumHeight = 0
            elevation = 0f; stateListAnimator = null
            setOnClickListener { showComposer() }
        }
        cameraBar.addView(keyboardButton, android.widget.FrameLayout.LayoutParams(dp(48), dp(48), android.view.Gravity.START).apply { leftMargin = dp(60) })
        paintRoundButton(keyboardButton)
        settingsButton=android.widget.ImageButton(this).apply {
            setImageResource(R.drawable.ic_settings);contentDescription=funText("설정","設定","Settings")
            minimumWidth=0;minimumHeight=0;setPadding(0,0,0,0);elevation=0f;stateListAnimator=null
            setOnClickListener { showSettingsMenu() }
        }
        cameraBar.addView(settingsButton,android.widget.FrameLayout.LayoutParams(dp(48),dp(48),android.view.Gravity.END).apply{rightMargin=dp(12)})
        paintRoundButton(settingsButton)
        val replyPrefs = getSharedPreferences("reply_options", MODE_PRIVATE)
        voiceMode = if (replyPrefs.contains("voice_mode")) replyPrefs.getInt("voice_mode", 0) else if (replyPrefs.getBoolean("quiet", false)) 2 else 0
        quickButton = Button(this).apply {
            textSize = 12f; isAllCaps = false; minWidth = 0; minimumWidth = 0
            setPadding(0, 0, 0, 0); elevation = 0f; stateListAnimator = null
            setOnClickListener { if (stopControlVisible || (::speech.isInitialized && speech.hasPlayback)) stopReplySpeech() else showQuickQuestions() }
        }
        paintButton(quickButton, false)
        cameraBar.addView(quickButton, android.widget.FrameLayout.LayoutParams(dp(120), dp(48), android.view.Gravity.CENTER))
        quietButton = android.widget.ImageButton(this).apply {
            setPadding(0, 0, 0, 0); minimumWidth = 0; minimumHeight = 0; elevation = 0f; stateListAnimator = null
            setOnClickListener {
                toggleReplyMute()
                android.widget.Toast.makeText(this@MainActivity, when (voiceMode) { 1 -> UiText.text(this@MainActivity, "다른 기기 답변 무음", "よそからの返事は無音", "Unprompted replies muted"); 2 -> UiText.text(this@MainActivity, "무음 모드 켜짐", "サイレントモード ON", "Silent mode on"); else -> UiText.text(this@MainActivity, "음성 답변 켜짐", "音声応答 ON", "All replies spoken") }, android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        cameraBar.addView(quietButton, android.widget.FrameLayout.LayoutParams(dp(48), dp(48), android.view.Gravity.END).apply { rightMargin = dp(60) })
        root.addView(cameraBar, LinearLayout.LayoutParams(-1, dp(48)))
        if (simpleMode) {
            // As on the Charm: no status row and no button bar. Camera and sound live on the side page.
            listOf<View>(deviceStatusRow, modeRow, languageRow, funStatus, cameraBar).forEach { root.removeView(it) }
            screen.onCamera = { cameraButton.performClick() }
            screen.onActivity = { stayAwake() }
            screen.onVoiceNote = { wav -> sendVoiceNote(wav) }
            screen.onDiscardQueuedNotes = { discardQueuedNotes() }
            screen.onOpenLink = { url -> openLink(url) }
            screen.onSpaces = { showSpaces() }
            SpaceFiles.link = { connection }
            screen.onRefreshBriefing = { requestBriefing() }
            screen.onAskBriefingItem = { item -> sendTypedMessage(item.prompt(), plainConversation = true) }
            screen.onUpdateBriefingItem = { item ->
                sendTypedMessage(BriefingPrompts.askToUpdateItem(latestBriefing, item), plainConversation = true)
            }
            // Settings with a few named values open a list of them all instead of stepping to the next on each tap.
            screen.settingsChoices = { title ->
                val ui = getSharedPreferences("gadget_ui", MODE_PRIVATE)
                when (title) {
                    "Sound" -> SettingsChoice(listOf("All", "Own only", "Silent"), { voiceMode }) { setReplyMode(it) }
                    "Avatar size" -> intArrayOf(100, 66, 33, 0).let { sizes -> SettingsChoice(listOf("Full height", "Large", "Medium", "Whole avatar"),
                        { sizes.indexOf(ui.getInt("avatar_zoom", 100)).coerceAtLeast(0) }) { ui.edit().putInt("avatar_zoom", sizes[it]).apply(); screen.requestLayout(); screen.invalidate() } }
                    "Screen timeout" -> intArrayOf(30, 60, 120, 300, 0).let { steps -> SettingsChoice(listOf("30 secs", "1 min", "2 mins", "5 mins", "Never"),
                        { steps.indexOf(ui.getInt("screen_timeout", 120)) }) { ui.edit().putInt("screen_timeout", steps[it]).apply(); stayAwake() } }
                    "Rotation" -> SettingsChoice(Tumble.entries.map { it.label }, { tumble.ordinal }) { ui.edit().putString("tumble", Tumble.entries[it].stored).apply() }
                    "Display language" -> SettingsChoice(DisplayLanguage.entries.map { it.flag + "  " + it.label }, { UiText.language(this).ordinal }) {
                        UiText.set(this, DisplayLanguage.entries[it]); refreshLanguageControls(); screen.refreshDisplayLanguage() }
                    "Without Muse's voice" -> SettingsChoice(listOf(VoiceFallback.label(true), VoiceFallback.label(false)), { if (systemVoiceFallback) 0 else 1 }) {
                        ui.edit().putBoolean("system_voice_fallback", it == 0).apply() }
                    else -> null
                }
            }
            screen.settingsRows = {
                val ui = getSharedPreferences("gadget_ui", MODE_PRIVATE)
                listOf(
                    SettingsRow("Device", "Sound", { when (voiceMode) { 1 -> "Own only"; 2 -> "Silent"; else -> "All" } }, icon = "sound", kind = RowKind.CHOICE, checked = { voiceMode == 0 }) { quietButton.performClick() },
                    SettingsRow("Device", "Follow-up window", { followUpWindowLabel() }, icon = "timeout", kind = RowKind.CHOICE) {
                        val steps = intArrayOf(15, 2); val at = steps.indexOf(followUpWindowMinutes())
                        getSharedPreferences("reply_options", MODE_PRIVATE).edit().putInt("followup_window", steps[(at + 1).mod(steps.size)]).apply() },
                    SettingsRow("Device", "Wi-Fi and system", icon = "wifi", kind = RowKind.NAV) { leftForCamera = true; startActivity(Intent(Settings.ACTION_SETTINGS)) },
                    SettingsRow("Device", "Bluetooth", icon = "bluetooth", kind = RowKind.NAV) { openBluetooth() },
                    SettingsRow("Device", "Music controls", { if (screen.music.allowed) "On" else "Off" }, icon = "music", kind = RowKind.TOGGLE, checked = { screen.music.allowed }) {
                        // Android only lets an app see what is playing once the owner switches this on.
                        leftForCamera = true; startActivity(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")) },
                    SettingsRow("Device", "Do Not Disturb", icon = "sound", kind = RowKind.NAV) {
                        openSystemSettings(android.provider.Settings.ACTION_SOUND_SETTINGS)
                    },
                    SettingsRow("Appearance", "Theme", { if (AvatarSync.chosenColor(this) == null) "Muse's colour" else "Custom" }, icon = "theme", kind = RowKind.NAV, swatch = { MuseTheme.accentBright(this) }) {
                        val was = AvatarSync.chosenColor(this)
                        val picker = ThemePicker(this, AvatarSync.ownColor(this), was) { screen.hideOverlay() }
                        screen.showOverlay(picker) {
                            val picked = picker.selectedColor
                            if (picked != was) {
                                ui.edit().apply { if (picked == null) remove("theme_colour") else putInt("theme_colour", picked) }.apply()
                                applyTheme()
                                screen.refreshSettings()
                            }
                        } },
                    SettingsRow("Appearance", "Avatar shape", { when (ui.getInt("avatar_shape", 50)) { 50 -> "Circle"; 35 -> "Squircle"; 20 -> "Rounded"; else -> "Square" } + ", cut ${ui.getInt("avatar_cut", 0)}%" }, icon = "theme", kind = RowKind.NAV) {
                        // A frame of the owner's own idle clip, so the page shows the real result.
                        val frame = AvatarSync.clip(this, "idle")?.let { clip ->
                            try { android.media.MediaMetadataRetriever().run { setDataSource(clip.path); val shot = getFrameAtTime(0); release(); shot } } catch (_: Exception) { null }
                        }
                        screen.showOverlay(CutPicker(this, ui.getInt("avatar_shape", 50), ui.getInt("avatar_cut", 0).coerceIn(0, 50), AvatarSync.accentBright(this), frame, screen.paleBackdrop,
                            { shape, cut -> ui.edit().putInt("avatar_shape", shape).putInt("avatar_cut", cut).apply(); screen.shapeVideo() }) { screen.hideOverlay(); screen.refreshSettings() }) },
                    SettingsRow("Appearance", "Avatar size", { when (ui.getInt("avatar_zoom", 100)) { 100 -> "Full height"; 66 -> "Large"; 33 -> "Medium"; else -> "Whole avatar" } }, icon = "sliders", kind = RowKind.CHOICE) {
                        // Steps from filling the height, where a wide avatar loses its sides, down to showing all of it.
                        ui.edit().putInt("avatar_zoom", when (ui.getInt("avatar_zoom", 100)) { 100 -> 66; 66 -> 33; 33 -> 0; else -> 100 }).apply()
                        screen.requestLayout(); screen.invalidate()
                    },
                    SettingsRow("Appearance", "Screen timeout", { screenTimeoutLabel() }, icon = "timeout", kind = RowKind.CHOICE) {
                        val steps = intArrayOf(30, 60, 120, 300, 0); val at = steps.indexOf(ui.getInt("screen_timeout", 120))
                        ui.edit().putInt("screen_timeout", steps[(at + 1).mod(steps.size)]).apply(); stayAwake() },
                    SettingsRow("Appearance", "Tray buttons", { TrayItems.label(ui.getStringSet("tray_hidden", emptySet()).orEmpty()) }, icon = "tray", kind = RowKind.NAV) {
                        // Which buttons rise from the bottom on a swipe up, and in what order: a tick to show one, arrows to move it.
                        // Settings has no tick: it always shows.
                        var order = TrayItems.order(ui.getString("tray_order", null))
                        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(4), dp(12), dp(4)) }
                        fun fill() {
                            list.removeAllViews()
                            for (item in order) {
                                val hidden = item in ui.getStringSet("tray_hidden", emptySet()).orEmpty()
                                val row = LinearLayout(this).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
                                if (item in TrayItems.choices) {
                                    row.addView(android.widget.CheckBox(this).apply {
                                        isChecked = !hidden; contentDescription = tr(TrayItems.name(item))
                                        setOnClickListener { ui.edit().putStringSet("tray_hidden", TrayItems.set(ui.getStringSet("tray_hidden", emptySet()).orEmpty(), item, isChecked)).apply(); screen.refreshSettings() }
                                    }, LinearLayout.LayoutParams(0, dp(48), 1f))
                                }
                                row.addView(TextView(this).apply { text = TrayItems.name(item); textSize = 16f; setTextColor(MuseTheme.ink) }, LinearLayout.LayoutParams(0, -2, 3f))
                                for (up in listOf(true, false)) row.addView(Button(this).apply {
                                    text = if (up) "\u2191" else "\u2193"; isEnabled = up && item != order.first() || !up && item != order.last()
                                    contentDescription = tr(if (up) "Move up" else "Move down")
                                    setOnClickListener { order = TrayItems.move(order, item, up); ui.edit().putString("tray_order", TrayItems.stored(order)).apply(); fill() }
                                }, LinearLayout.LayoutParams(dp(44), dp(44)))
                                list.addView(row)
                            }
                        }
                        fill()
                        MuseAlertDialogBuilder(this).setTitle("Tray buttons").setView(android.widget.ScrollView(this).apply { addView(list) })
                            .setPositiveButton("Close", null).show() },
                    SettingsRow("Appearance", "Conversation", { if (ui.getString("chat_style", "charm") == "sides") "Sides" else "Charm" }, icon = "chat", kind = RowKind.CHOICE) {
                        // Charm: centred bubbles with the Muse small at the bottom, as on the Charm. Sides: the owner's bubbles right, Muse's left, the Muse in a corner.
                        ui.edit().putString("chat_style", if (ui.getString("chat_style", "charm") == "sides") "charm" else "sides").apply()
                        screen.readChatStyle(); renderConversation() },
                    SettingsRow("Appearance", "Rotation", { tumble.label }, icon = "refresh", kind = RowKind.CHOICE) {
                        // Whether the Muse tumbles over when the device is held upside down: as Android's rotation lock says, always, or never.
                        ui.edit().putString("tumble", tumble.next().stored).apply() },
                    SettingsRow("Appearance", "Display language", { UiText.language(this).label }, icon = "chat", kind = RowKind.CHOICE) {
                        UiText.set(this, DisplayLanguage.entries[(UiText.language(this).ordinal + 1) % DisplayLanguage.entries.size])
                        refreshLanguageControls(); screen.refreshDisplayLanguage() },
                    SettingsRow("Device", "Buzz on hold", { if (ui.getBoolean("buzz_on_hold", false)) "On" else "Off" }, icon = "sound", kind = RowKind.TOGGLE, checked = { ui.getBoolean("buzz_on_hold", false) }) {
                        ui.edit().putBoolean("buzz_on_hold", !ui.getBoolean("buzz_on_hold", false)).apply() },
                    SettingsRow("Accessibility", "Text size", { "${ReadingSettings.size(this).toInt()} sp" }, icon = "sliders", kind = RowKind.CHOICE) { showTextSizeSettings() },
                    SettingsRow("Accessibility", "Color correction", icon = "theme", kind = RowKind.NAV) {
                        openSystemSettings("android.settings.COLOR_CORRECTION_SETTINGS", android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    },
                    SettingsRow("Accessibility", "Screen reader", icon = "voice", kind = RowKind.NAV) {
                        openSystemSettings(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    },
                    SettingsRow("Accessibility", "Mono audio", icon = "sound", kind = RowKind.NAV) {
                        openSystemSettings(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    },
                    SettingsRow("Side button", "Accessibility service", { if (SideButtonService.instance != null) "On" else "Off" }, icon = "button", kind = RowKind.STATUS) { leftForCamera = true; startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                    SettingsRow("Side button", "Single tap", { sideTapLabel() }, icon = "tap", kind = RowKind.CHOICE) { cycleSideTap() },
                    SettingsRow("Side button", "Double-tap", { sideDoubleTapLabel() }, icon = "double_tap", kind = RowKind.CHOICE) { cycleSideDoubleTap() },
                    SettingsRow("Agent", "Muse's own voice", { if (museVoice) "On" else "Off" }, icon = "voice", kind = RowKind.TOGGLE, checked = { museVoice }) {
                        ui.edit().putBoolean("muse_voice", !museVoice).apply(); connection?.voiceReplies = museVoice },
                    SettingsRow("Agent", "Without Muse's voice", { VoiceFallback.label(systemVoiceFallback) }, icon = "voice", kind = RowKind.CHOICE) {
                        // Muse has no audio for what it says unprompted: read it in Android's voice, or only show it.
                        ui.edit().putBoolean("system_voice_fallback", !systemVoiceFallback).apply() },
                    SettingsRow("Agent", "Ignored from Muse", { unhandled.all.size.let { if (it == 0) "Nothing" else "$it kinds" } }, icon = "link", kind = RowKind.NAV) {
                        // What Muse sent that this app has no use for yet: names and counts, a hint at features to add.
                        val rows = unhandled.all.entries.sortedByDescending { (it.value as? Int) ?: 0 }.joinToString("\n") { "${it.key.substringAfter(':')}  \u00D7${it.value}  (${it.key.substringBefore(':')})" }
                        MuseAlertDialogBuilder(this).setTitle("Ignored from Muse")
                            .setMessage(rows.ifBlank { "Nothing so far. Commands, events and cards Muse sends that this app does not handle are counted here." })
                            .setNegativeButton("Close", null)
                            .setPositiveButton("Clear") { _, _ -> unhandled.edit().clear().apply(); screen.refreshSettings() }.show() },
                    SettingsRow("Agent", "Live call", { if (inCall) "On a call. Tap to end" else if (gadgetReady && (!connected || connection?.viaTunnel == true)) "Needs Wi-Fi. Not available over the phone link" else "Tap, or double press the side button" }, icon = "voice", kind = RowKind.NAV) { if (inCall) endCall() else startVideoCall() },
                    SettingsRow("Agent", "Phone link", { phoneLinkLabel() }, icon = "bluetooth", kind = RowKind.NAV) { togglePhoneLink() },
                    SettingsRow("Agent", "Android RPA bonding", { androidRpaBondingLabel() }, icon = "link", kind = RowKind.NAV) { toggleAndroidRpaBonding() },
                    SettingsRow("Agent", "Reconnect to Muse", { if (connected) "Connected" else "Offline" }, icon = "link", kind = RowKind.STATUS) { disconnect(); connect() },
                    SettingsRow("Agent", "Refresh avatar", { avatarStatus }, icon = "refresh", kind = RowKind.STATUS) {
                        val link = connection
                        if (link == null || !connected) { avatarStatus = "Not connected"; screen.refreshSettings(); return@SettingsRow }
                        getSharedPreferences("avatar_sync", MODE_PRIVATE).edit().remove("revision").apply()
                        avatarStatus = "Checking…"; screen.refreshSettings()
                        scope.launch {
                            withContext(Dispatchers.IO) { AvatarSync.sync(applicationContext, link) { runOnUiThread { screen.refreshAvatar() } } }
                            val clips = AvatarSync.CLIPS.count { AvatarSync.clip(applicationContext, it) != null }
                            avatarStatus = when {
                                AvatarSync.still(applicationContext) == null -> "Could not load"
                                clips == 0 -> "Picture only"
                                else -> "Up to date"
                            }
                            screen.refreshSettings()
                        }
                    },
                    SettingsRow("System", "Default assistant", { assistantLabel() }, icon = "voice", kind = RowKind.NAV) { openSystemSettings(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS) },
                    SettingsRow("System", "Version", { BuildConfig.VERSION_NAME + (UpdateCheck.newer(this)?.let { ", $it is out" } ?: "") }, icon = "refresh", kind = RowKind.NAV) {
                        val newer = UpdateCheck.newer(this)
                        MuseAlertDialogBuilder(this).setTitle(if (newer == null) "Version ${BuildConfig.VERSION_NAME}" else "Version $newer is out")
                            .setMessage(if (newer == null) "This is the newest version the device knows of. It checks once a day."
                                else "This device runs ${BuildConfig.VERSION_NAME}. To update, connect it to the computer by USB and run scripts/install.sh in the r1-muse folder, or ask your coding agent to update it. Pairing and settings are kept.")
                            .setPositiveButton("Close", null).show() },
                    SettingsRow("System", "Setup check", { doctorSummary() }, icon = "check", kind = RowKind.STATUS) { showSetupDoctor() },
                    SettingsRow("System", "Pair with Muse again", icon = "pair", kind = RowKind.ACTION) { confirmRepairPairing() },
                    SettingsRow("System", "Apps", icon = "apps", kind = RowKind.NAV) { openApps() },
                    SettingsRow("System", "About", { "v" + BuildConfig.VERSION_NAME }, icon = "check", kind = RowKind.STATUS) { showAbout() },
                    SettingsRow("System", "Show all features", icon = "sliders", kind = RowKind.NAV) { ui.edit().putBoolean("simple", false).apply(); recreate() })
            }
            screen.onToggleSound = { quietButton.performClick() }
            screen.isSoundOn = { !quietMode }
        }
        dev.cameronpak.muser1.transport.Unhandled.sink = { kind, name ->
            val key = "$kind:$name"
            if (unhandled.contains(key) || unhandled.all.size < 60) unhandled.edit().putInt(key, unhandled.getInt(key, 0) + 1).apply()
        }
        setContentView(root)
        refreshLanguageControls()
        enterFullscreen()
        speech = SpeechOutput(this) { state ->
            if (sending && (state.contains("실패") || state in setOf("AUDIO BUSY", "AUDIO INTERRUPTED", "SPEECH FAILED", "SPEECH UNAVAILABLE"))) {
                replySpeechStopped = true
                if (continuous) stopContinuous()
            }
            if (recording || sending) return@SpeechOutput
            updateStatus(state)
            if (continuous) {
                if (state == "READY") scheduleListening()
                else if (state.contains("실패") || state == "AUDIO BUSY" || state == "AUDIO INTERRUPTED") stopContinuous()
            }
            if (state != "MUSE IS SPEAKING" && !recording && !sending)
                releaseScreenAwake()
        }
        speech.onReading = { text, offset -> screen.followSpeech(text, offset) }
        speech.onReadingEnd = { screen.endSpeechFollow() }
        if (BuildConfig.DEBUG) scope.launch(Dispatchers.IO) { testHookKey() }
        if (Build.VERSION.SDK_INT >= 33) {
            backCallback = android.window.OnBackInvokedCallback { dispatchBack() }.also {
                onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, it)
            }
        }
        takeShare(intent)
    }

    @Synchronized
    private fun testHookKey(): String {
        val file = java.io.File(noBackupFilesDir, "test-hook-key")
        if (file.exists() && file.length() in 16..128) return runCatching { file.readText().trim() }.getOrDefault("")
        val bytes = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
        val token = bytes.joinToString("") { "%02x".format(it) }
        runCatching { file.writeText(token) }
        return token
    }

    /** Re-derive the home surfaces from the Muse's colour without rebuilding the activity. */
    private fun applyTheme() {
        screen.applyTheme()
        paintClockStatus()
        if (::cameraButton.isInitialized) paintRoundButton(cameraButton)
        if (::keyboardButton.isInitialized) paintRoundButton(keyboardButton)
        if (::settingsButton.isInitialized) paintRoundButton(settingsButton)
        refreshBatteryStatus()
        refreshQuickControls()
        if (hasConversation) renderConversation()
    }

    private fun paintRoundButton(button: android.widget.ImageButton) {
        val circle = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(MuseTheme.accentBright(this@MainActivity))
        }
        button.background = android.graphics.drawable.InsetDrawable(circle, (8 * resources.displayMetrics.density).toInt())
    }

    private fun paintClockStatus() {
        if (!::clockStatus.isInitialized) return
        clockStatus.setTextColor(MuseTheme.accentBright(this))
        clockStatus.background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = (12 * resources.displayMetrics.density).toFloat()
            setColor(MuseTheme.panel)
            setStroke((1 * resources.displayMetrics.density).toInt(), MuseTheme.panelStroke)
        }
    }

    private fun paintButton(button: Button, selected: Boolean) {
        val accent = MuseTheme.accentBright(this)
        val body = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = 100f
            setColor(if (selected) accent else MuseTheme.panel)
            setStroke(1, if (selected) accent else MuseTheme.panelStroke)
        }
        val inset = (8 * resources.displayMetrics.density).toInt()
        button.background = android.graphics.drawable.InsetDrawable(body, 3, inset, 3, inset)
        button.setTextColor(if (selected) MuseTheme.onAccent(accent) else MuseTheme.ink)
        button.alpha = if (button.isEnabled) 1f else .45f
    }

    private fun showDisplayLanguages() {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 12, 16, 12)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(MuseTheme.panel); cornerRadius = 20f; setStroke(1, MuseTheme.panelStroke)
            }
        }
        content.addView(TextView(this).apply { text = tr("표시 언어"); textSize = 12f; setTextColor(MuseTheme.inkMuted); setPadding(12, 8, 12, 10) })
        val selected = UiText.language(this)
        for (language in DisplayLanguage.entries) {
            content.addView(TextView(this).apply {
                text = "${language.flag}  ${language.label}" + if (selected == language) "  ✓" else ""
                textSize = 16f; gravity = android.view.Gravity.CENTER_VERTICAL
                setTextColor(if (selected == language) MuseTheme.accentBright(this@MainActivity) else MuseTheme.ink)
                setPadding(12, 0, 12, 0)
                contentDescription = language.label
                setOnClickListener {
                    UiText.set(this@MainActivity, language)
                    displayLanguagePopup?.dismiss()
                    refreshLanguageControls(); screen.refreshDisplayLanguage()
                    if (hasConversation) renderConversation()
                }
            }, LinearLayout.LayoutParams(-1, (48 * resources.displayMetrics.density).toInt()))
        }
        displayLanguagePopup = android.widget.PopupWindow(content, (190 * resources.displayMetrics.density).toInt(), -2, true).apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            elevation = 8f; isOutsideTouchable = true
            showAsDropDown(displayLanguageButton, 0, 0, android.view.Gravity.END)
        }
    }

    private fun refreshQuickControls() {
        if (!::quietButton.isInitialized) return
        stopControlVisible=::speech.isInitialized && speech.hasPlayback
        quickButton.text = if(stopControlVisible)UiText.text(this,"■ 음성 정지","■ 音声停止","■ Stop voice")else UiText.text(this, "빠른 기능", "クイック機能", "Quick actions")
        quickButton.contentDescription=quickButton.text
        paintButton(quickButton,stopControlVisible)
        quietButton.setImageResource(if (voiceMode == 2) R.drawable.ic_quiet else R.drawable.ic_speaker)
        quietButton.imageTintList=android.content.res.ColorStateList.valueOf(when(voiceMode){2->MuseTheme.inkMuted;1->MuseTheme.ink;else->MuseTheme.onAccent(MuseTheme.accentBright(this))})
        quietButton.contentDescription = when (voiceMode) { 1 -> UiText.text(this, "다른 기기 답변 무음: 눌러서 변경", "よそからの返事は無音: タップして変更", "Unprompted muted: tap to change"); 2 -> UiText.text(this, "음성 OFF: 눌러서 켜기", "音声 OFF: タップして変更", "Voice OFF: tap to change"); else -> UiText.text(this, "음성 ON: 눌러서 끄기", "全部の返事を再生: タップして変更", "All replies spoken: tap to change") }
        val circle = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(when (voiceMode) { 0 -> MuseTheme.accentBright(this@MainActivity); 1 -> MuseTheme.inkMuted; else -> MuseTheme.panel })
            setStroke(1, MuseTheme.panelStroke)
        }
        quietButton.background = android.graphics.drawable.InsetDrawable(circle, (8 * resources.displayMetrics.density).toInt())
    }

    internal fun stopReplySpeech(){
        replySpeechStopped=true
        speech.stop()
        releaseScreenAwake()
        refreshQuickControls()
        updateStatus("READY")
        if(continuous && !sending && !recording)scheduleListening()
    }

    override fun onNewIntent(next:Intent) {
        super.onNewIntent(next);setIntent(next)
        // Test hook. Debug builds only, behind a toggle or a per-install token readable over adb.
        takeShare(next)
        val hook = next.getStringExtra("r1_test") ?: return
        val enabled = getSharedPreferences("gadget_ui", MODE_PRIVATE).getBoolean("test_hooks", false)
        if (!TestHookGate.allow(BuildConfig.DEBUG, enabled, testHookKey(), next.getStringExtra("r1_hook_key"))) return
        runCatching {
            when (hook) { "work" -> { screen.setWorking(true); screen.activityNote = next.getStringExtra("text").orEmpty(); screen.postDelayed({ screen.setWorking(false); screen.activityNote = "" }, 9000) }; "lock" -> screen.postDelayed({ toggleRest() }, 1200); "music" -> screen.music.fake("River Flows in You", "Brooklyn Duo", AvatarSync.still(this)?.let { android.graphics.BitmapFactory.decodeFile(it.path) }); "musiccard" -> screen.openMusic(); "bluetooth" -> openBluetooth(); "apps" -> openApps(); "weather" -> showAnswerCard("weather", org.json.JSONObject().put("condition", next.getStringExtra("text") ?: "Cloudy").put("temperature", 42).put("location", "Sample City").put("rain_percent", 2).put("wind", "NW 4 mph").put("night", next.getIntExtra("n", 0) == 1), "t" + System.currentTimeMillis()); "score" -> showAnswerCard("score", org.json.JSONObject().put("league", "NBA").put("status", "Final").put("away_team", "BOS").put("away_score", 105).put("home_team", "CHA").put("home_score", 99), "t" + System.currentTimeMillis()); "briefing" -> showAnswerCard("card", org.json.JSONObject().put("label", "TONIGHT").put("title", "Christmas parade").put("body", "Starts at 7 on Main Street. Roads close from 6. Park at the school lot."), "t" + System.currentTimeMillis()); "timer" -> { android.util.Log.i("MuseR1", "timer test: exact=" + LocalClock.exact(this)); if (LocalClock.exact(this)) { LocalClock.add(this, ClockCommand("timer", seconds = next.getIntExtra("n", 8).toLong(), title = "Test")); watchClock() } }; "alarm" -> screen.showOverlay(AlarmCard(this, { screen.hideOverlay() }, { screen.hideOverlay() }).apply { title = "Alarm 1"; time = "04:47" }); "theme" -> screen.showOverlay(ThemePicker(this, AvatarSync.ownColor(this), AvatarSync.chosenColor(this)) { screen.hideOverlay() }); "tumble" -> screen.tumble(); "celebrate" -> screen.celebrate(); "wake" -> screen.wake(); "tray" -> screen.openTray(); "options" -> screen.showOptions(listOf("Mar 12-16, 4 nights", "Mar 12-17, 5 nights", "Let it lapse")) { index -> android.util.Log.i("MuseR1", "test option picked $index") }; "rest" -> screen.postDelayed({ toggleRest() }, 1500); "pill" -> screen.flashPill("Device hot", 6000); "shape" -> connection?.let { c -> scope.launch(Dispatchers.IO) { runCatching { c.debugShape(next.getIntExtra("n", 10)) }.onFailure { android.util.Log.i("MuseR1", "shape failed " + it) } } }; "cards" -> connection?.let { c -> scope.launch(Dispatchers.IO) { runCatching { c.replayCards(next.getIntExtra("n", 60)) }.onFailure { android.util.Log.i("MuseR1", "cards failed " + it) } } }; "pics" -> connection?.let { c -> scope.launch { val paths = runCatching { withContext(Dispatchers.IO) { c.recentImagePaths() } }.getOrDefault(emptyList()); android.util.Log.i("MuseR1", "pics: " + paths.size); if (paths.isNotEmpty()) receiveImages("test-" + System.currentTimeMillis(), paths) } }; "outside" -> next.getStringExtra("text")?.let { receiveOutside("test-" + System.currentTimeMillis(), it, OutsideRouting.Candidate(deviceOrigin = OutsideRouting.DeviceOrigin.OURS)) }; "say" -> next.getStringExtra("text")?.let { sendTypedMessage(it, plainConversation = true) }; "news" -> receiveOutside("test-" + System.currentTimeMillis(), "Flight to Rome just got cheaper. Ready to book?", OutsideRouting.Candidate(deviceOrigin = OutsideRouting.DeviceOrigin.OURS)) }
        }.onFailure { android.util.Log.w("MuseR1", "test hook ignored: " + it.javaClass.simpleName) }
    }
    internal fun toggleReplyMute() = setReplyMode((voiceMode + 1) % 3)
    /** 0 reads every reply aloud, 1 only replies to what was said here, 2 none. */
    private fun setReplyMode(mode: Int) {
        voiceMode = mode.coerceIn(0, 2)
        getSharedPreferences("reply_options", MODE_PRIVATE).edit().putInt("voice_mode", voiceMode).apply()
        if (voiceMode != 0) {
            speech.stop()
            if (continuous && !sending && !recording) scheduleListening()
        }
        refreshQuickControls()
    }



    private fun showQuickQuestions() {
        if (recording || sending || quickDialog != null || composer != null) return
        stopContinuous(); speech.stop()
        val labels = arrayOf(
            UiText.text(this, "사진 속 글자 번역", "写真の文字を翻訳", "Translate photo text"),
            UiText.text(this, "사진으로 물어보기", "写真で質問", "Ask about a photo"),
            UiText.text(this, "대화 요약", "会話を要約", "Summarize conversation"),
            UiText.text(this, "쉽게 설명해 줘", "わかりやすく説明", "Explain simply"),
            UiText.text(this, "즐겨찾기", "お気に入り", "Favorites"),
            UiText.text(this, "대화 검색", "会話検索", "Search conversations"),
            UiText.text(this, "음성 메모", "音声メモ", "Voice memos"),
            UiText.text(this, "이전 사진에 이어 질문", "前の写真に続けて質問", "Follow up on photo"),
            UiText.text(this, "글자 크기·음성 속도", "文字サイズ・音声速度", "Text size & voice speed"),
            UiText.text(this,"알람·타이머","アラーム・タイマー","Alarms & timers"),
            UiText.text(this,"화면 자동 꺼짐","画面の自動消灯","Screen timeout"),
            UiText.text(this,"일정·약속 리마인더","予定リマインダー","Appointment reminders"),
            UiText.text(this,"충전 중 탁상시계","充電中の置き時計","Charging desk clock"),
            funText("반응하는 아바타","アバターの動き","Reactive avatar"),funText("카메라 보물찾기","カメラ宝探し","Camera treasure hunt"),funText("한·일·영 회화 파트너","韓・日・英 会話パートナー","Conversation partner"))
        // Display order is separate from action IDs so reordered rows retain their behavior.
        val actionOrder = listOf(
            9, 11, 6,       // Daily tools: alarms, reminders, voice memos.
            0, 1, 7,        // Photo translation, questions, follow-up.
            2, 3, 4, 5,     // Conversation helpers and saved history.
            15, 14          // Practice and play. Preferences live in Settings.
        )
        val orderedLabels = actionOrder.map { labels[it] }.toTypedArray()
        quickDialog = MuseAlertDialogBuilder(this).setTitle(UiText.text(this, "빠른 기능", "クイック機能", "Quick actions"))
            .setItems(orderedLabels) { _, position ->
                val which = actionOrder[position]
                when (which) {
                    7 -> {
                        val photo = PhotoQuestion.last
                        if (photo == null) screen.showNotice(UiText.text(this, "먼저 사진을 찍어 Muse에 보내 주세요. 앱이 종료되면 사진은 기억하지 않습니다.", "先に写真をMuseに送ってください。アプリ終了後は写真を保持しません。", "Send a photo first. Photos are not retained after the app process ends."))
                        else controls = MuseAlertDialogBuilder(this).setTitle(UiText.text(this, "이전 사진", "前の写真", "Previous photo"))
                            .setItems(arrayOf(UiText.text(this, "같은 사진으로 질문", "同じ写真で質問", "Ask with same photo"), UiText.text(this, "사진 기억 지우기", "写真を忘れる", "Forget photo"))) { _, choice ->
                                if (choice == 0) showComposer("", true, photo) else PhotoQuestion.last = null
                            }.show()
                    }
                    8 -> showReadingSettings()
                    9 -> showClockPanel()
                    10 -> showScreenTimeoutSettings()
                    11 -> showClockPanel(ClockCommand("reminder"))
                    12 -> showDeskClockSettings()
                    13 -> controls=MuseAlertDialogBuilder(this).setTitle(funText("반응하는 아바타","アバターの動き","Reactive avatar"))
                        .setSingleChoiceItems(arrayOf(funText("켜기","オン","On"),funText("끄기","オフ","Off")),if(getSharedPreferences("gadget_ui",MODE_PRIVATE).getBoolean("reactive_avatar",true))0 else 1){d,index->getSharedPreferences("gadget_ui",MODE_PRIVATE).edit().putBoolean("reactive_avatar",index==0).apply();screen.invalidateAvatar();d.dismiss()}.show()
                    14 -> showHunt()
                    15 -> choosePractice()
                    4, 5, 6 -> startActivity(Intent(this, LibraryActivity::class.java).putExtra("mode", when(which) { 4 -> 1; 6 -> 2; else -> 0 }))
                    0, 1 -> startActivity(Intent(this, CameraActivity::class.java).putExtra("translate_photo", which == 0))
                    2 -> showComposer(UiText.text(this, "지금까지 대화의 핵심을 한국어로 짧게 요약해 줘.", "これまでの会話の要点を日本語で短くまとめて。", "Briefly summarize the key points of our conversation in English."), true)
                    3 -> showComposer(UiText.text(this, "방금 답변을 쉬운 말과 예시로 한국어로 설명해 줘.", "直前の回答をやさしい日本語と例で説明して。", "Explain your last answer in simple English with an example."), true)
                }
            }.setNegativeButton(tr("닫기"), null).create().also { dialog ->
                dialog.setOnDismissListener { quickDialog = null }; dialog.show()
            }
    }

    private val keepScreenAwake get() = getSharedPreferences("reading", MODE_PRIVATE).getBoolean("keep_screen_awake", false)

    private fun releaseScreenAwake() {
        if (keepScreenAwake) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    @Suppress("DEPRECATION")
    private fun wifiSettingsSummary():String {
        if(BuildConfig.DEMO)return "Offline demo · Sample Wi-Fi"
        val wifi=getSystemService(android.net.wifi.WifiManager::class.java)
        if(!wifi.isWifiEnabled)return funText("꺼짐 · 눌러 연결","オフ · タップして接続","Off · Tap to connect")
        val cm=getSystemService(android.net.ConnectivityManager::class.java)
        val caps=cm.allNetworks.mapNotNull { cm.getNetworkCapabilities(it) }
            .firstOrNull { it.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) && it.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) }
        return when {
            caps==null->funText("연결되지 않음 · 네트워크 선택","未接続 · ネットワークを選択","Not connected · Choose a network")
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)->funText("연결됨 · 인터넷 사용 가능","接続済み · インターネット利用可","Connected · Internet available")
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)->funText("Wi-Fi 연결됨 · 로그인 필요","Wi-Fi接続済み · ログインが必要","Wi-Fi connected · Sign-in needed")
            else->funText("Wi-Fi 연결됨 · 인터넷 미확인","Wi-Fi接続済み · インターネット未確認","Wi-Fi connected · Internet unconfirmed")
        }
    }
    private fun showSettingsMenu() {
        if(recording || sending || composer!=null || settingsDialog?.isShowing==true)return
        stopContinuous(false);speech.stop();closeDeskClock()
        val connection=funText("연결","接続","Connection")
        val appearance=funText("화면·소리","画面・サウンド","Display & sound")
        fun entry(id:String,title:String,subtitle:String,section:String=appearance,action:()->Unit)=MuseSettingsDialog.Entry(id,title,subtitle,section,action)
        val entries=listOf(
            entry("wifi","Wi-Fi","",connection){openWifiPanel()},
            entry("reading",funText("글자 크기·음성 속도","文字サイズ・音声速度","Text size & voice speed"),funText("편하게 읽고 듣기","読みやすさ・聞きやすさ","Reading and speech preferences")){showReadingSettings()},
            entry("waiting_voice",funText("대기 음성","待機音声","Waiting voice"),funText("응답을 기다릴 때 짧게 안내","応答を待つ間に短くご案内","Short cue while waiting")){showWaitingVoiceSettings()},
            entry("volume",funText("음량","音量","Volume"),funText("음성 답변·배경음 크기","音声応答・BGMの音量","Voice and music volume")){showVolumeSettings()},
            entry("brightness",funText("화면 밝기","画面の明るさ","Screen brightness"),funText("시스템 또는 20–100% 선택","システムまたは20–100%","System or 20–100%")){showBrightnessSettings()},
            entry("screen",funText("화면 자동 꺼짐","画面の自動消灯","Screen timeout"),funText("Muse 화면 계속 켜기 선택","Muse画面の常時点灯","Choose whether Muse stays awake")){showScreenTimeoutSettings()},
            entry("clock",funText("충전 중 탁상시계","充電中の置き時計","Charging desk clock"),funText("시계 표시·전환 대기 시간","時計表示・切替待ち時間","Clock display and idle delay")){showDeskClockSettings()},
            entry("avatar",funText("반응하는 아바타","アバターの動き","Reactive avatar"),funText("대화 중 아바타 움직임","会話中のアバターの動き","Avatar animation during conversation")){showAvatarSettings()},
            entry("language",funText("표시 언어","表示言語","Display language"),"한국어 · 日本語 · English"){showSettingsLanguage()},
            entry("power",funText("전원 끄기","電源を切る","Power off"),funText("Android 전원 메뉴 열기","Androidの電源メニューを開く","Open Android's power menu"),funText("기기","端末","Device")){requestPowerMenu()}
        )
        settingsDialog=MuseSettingsDialog(this,entries,::wifiSettingsSummary){
            if(connected)funText("Muse 연결됨 · 사이드 버튼·시스템","Muse接続済み · ボタン・システム","Muse connected · Buttons and system")
            else funText("Muse 연결 안 됨 · 페어링·사이드 버튼","Muse未接続 · ペアリング・ボタン","Muse offline · Pairing and side button")
        }.also { d-> d.setOnDismissListener{settingsDialog=null;lastInteraction=android.os.SystemClock.elapsedRealtime()};d.show() }
    }
    private fun requestPowerMenu(confirmed: Boolean = false) {
        val service = SideButtonService.powerMenuService(this)
        fun notice(text: String) = android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_LONG).show()
        when (PowerMenuRequest.decide(recording, sending, service != null, confirmed)) {
            PowerMenuRequest.Action.IGNORE -> Unit
            PowerMenuRequest.Action.SERVICE_REQUIRED -> notice(funText(
                "옆 버튼 제어를 켜야 사용할 수 있어요", "サイドボタン操作を有効にしてください", "Enable Side button controls to use this"))
            PowerMenuRequest.Action.CONFIRM -> {
                if (controls?.isShowing == true) return
                controls = MuseAlertDialogBuilder(this)
                    .setTitle(funText("전원 메뉴를 열까요?", "電源メニューを開きますか？", "Open the power menu?"))
                    .setNegativeButton(tr("Cancel"), null)
                    .setPositiveButton(funText("열기", "開く", "Open")) { _, _ -> requestPowerMenu(confirmed = true) }
                    .show()
            }
            PowerMenuRequest.Action.OPEN_POWER_MENU -> if (service?.openPowerMenu() != true) notice(funText(
                "전원 메뉴를 열지 못했어요. 다시 시도해 주세요.", "電源メニューを開けませんでした。もう一度お試しください。", "Couldn't open the power menu. Try again."))
        }
    }
    private fun showWaitingVoiceSettings() {
        controls = MuseAlertDialogBuilder(this).setTitle(funText("대기 음성", "待機音声", "Waiting voice"))
            .setSingleChoiceItems(arrayOf(funText("켜기", "オン", "On"), funText("끄기", "オフ", "Off")), if (waitingVoiceEnabled) 0 else 1) { dialog, index ->
                getSharedPreferences("reply_options", MODE_PRIVATE).edit().putBoolean("waiting_voice", index == 0).apply()
                if (index != 0) speech.cancelWarmup()
                dialog.dismiss()
            }.setNegativeButton(tr("닫기"), null).show()
    }

    private fun openWifiPanel() {
        if(BuildConfig.DEMO)return
        // Password entry stays in Android's trusted Wi-Fi dialog; Muse never receives it.
        returnToSettings=true
        try { startActivity(Intent(Settings.Panel.ACTION_WIFI)) }
        catch(_:android.content.ActivityNotFoundException) {
            try { startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
            catch(_:android.content.ActivityNotFoundException) { returnToSettings=false;android.widget.Toast.makeText(this,funText("Wi-Fi 설정을 열 수 없습니다","Wi-Fi設定を開けません","Wi-Fi settings unavailable"),android.widget.Toast.LENGTH_SHORT).show() }
        }
    }
    private fun showAvatarSettings() {
        controls=MuseAlertDialogBuilder(this).setTitle(funText("반응하는 아바타","アバターの動き","Reactive avatar"))
            .setSingleChoiceItems(arrayOf(funText("켜기","オン","On"),funText("끄기","オフ","Off")),if(getSharedPreferences("gadget_ui",MODE_PRIVATE).getBoolean("reactive_avatar",true))0 else 1){d,index->
                getSharedPreferences("gadget_ui",MODE_PRIVATE).edit().putBoolean("reactive_avatar",index==0).apply();screen.invalidateAvatar();d.dismiss()
            }.setNegativeButton(tr("닫기"),null).show()
    }
    private fun showBrightnessSettings() {
        controls=BrightnessDialog(this).also {it.show()}
    }
    private fun showSettingsLanguage() {
        controls=MuseAlertDialogBuilder(this).setTitle(funText("표시 언어","表示言語","Display language"))
            .setSingleChoiceItems(DisplayLanguage.entries.map{"${it.flag} ${it.label}"}.toTypedArray(),UiText.language(this).ordinal){d,index->
                UiText.set(this,DisplayLanguage.entries[index]);refreshLanguageControls();screen.refreshDisplayLanguage();if(hasConversation)renderConversation()
                d.dismiss();settingsDialog?.dismiss();showSettingsMenu()
            }.setNegativeButton(tr("닫기"),null).show()
    }
    private fun showVolumeSettings() {
        val audio=getSystemService(AudioManager::class.java)
        val content=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(24,8,24,8)}
        val label=TextView(this).apply{textSize=16f;gravity=android.view.Gravity.CENTER}
        val slider=android.widget.SeekBar(this).apply{max=audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);progress=audio.getStreamVolume(AudioManager.STREAM_MUSIC)}
        fun update(){label.text="${slider.progress} / ${slider.max}"}
        slider.setOnSeekBarChangeListener(object:android.widget.SeekBar.OnSeekBarChangeListener{
            override fun onProgressChanged(bar:android.widget.SeekBar,value:Int,fromUser:Boolean){if(fromUser)audio.setStreamVolume(AudioManager.STREAM_MUSIC,value,0);update()}
            override fun onStartTrackingTouch(bar:android.widget.SeekBar){}
            override fun onStopTrackingTouch(bar:android.widget.SeekBar){}
        })
        content.addView(label);content.addView(slider,LinearLayout.LayoutParams(-1,(64*resources.displayMetrics.density).toInt()));update()
        controls=MuseAlertDialogBuilder(this).setTitle(funText("음량","音量","Volume")).setView(content).setNegativeButton(tr("닫기"),null).show()
    }

    private fun showScreenTimeoutSettings() {
        controls = MuseAlertDialogBuilder(this)
            .setTitle(UiText.text(this, "화면 자동 꺼짐", "画面の自動消灯", "Screen timeout"))
            .setSingleChoiceItems(arrayOf(
                UiText.text(this, "켜기 · 일정 시간 후 꺼짐", "オン · 一定時間で消灯", "On · turn off after inactivity"),
                UiText.text(this, "끄기 · Muse 화면 계속 켜기", "オフ · Muse画面を点灯したまま", "Off · keep Muse screen on")
            ), if (keepScreenAwake) 1 else 0) { dialog, choice ->
                getSharedPreferences("reading", MODE_PRIVATE).edit().putBoolean("keep_screen_awake", choice == 1).apply()
                releaseScreenAwake()
                dialog.dismiss()
            }
            .setNegativeButton(tr("닫기"), null).show()
        if (keepScreenAwake) controls?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /** Opens an Android settings page. The Charm reaches the same pages from its own Settings list. */
    private fun openSystemSettings(action: String, fallback: String = android.provider.Settings.ACTION_SETTINGS) {
        leftForCamera = true
        try { startActivity(Intent(action)) }
        catch (_: Exception) { runCatching { startActivity(Intent(fallback)) } }
    }

    private fun showAbout() {
        controls = MuseAlertDialogBuilder(this)
            .setTitle("About")
            .setMessage("Muse on the Rabbit R1 " + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")\n" +
                "Android " + android.os.Build.VERSION.RELEASE + " · " + android.os.Build.MODEL + "\n\n" +
                "Not affiliated with Meta or Rabbit.")
            .setPositiveButton("OK", null).show()
    }

    private fun confirmRepairPairing() {
        if (controls?.isShowing == true) return
        controls = MuseAlertDialogBuilder(this)
            .setTitle(funText("Muse 다시 페어링", "Museと再ペアリング", "Pair with Muse again?"))
            .setMessage(funText("현재 연결을 끊고 페어링을 시작합니다.", "現在の接続を切ってペアリングを開始します。", "Disconnects Muse and opens pairing."))
            .setNegativeButton(tr("Cancel"), null)
            .setPositiveButton(funText("페어링", "ペアリング", "Pair")) { _, _ ->
                screen.showHome()
                disconnect()
                repairPairingRequested = true
                startPairing()
            }
            .show()
    }

    /** The Charm walks a new owner through its controls once; this is the same tour on the R1. */
    private fun maybeShowWalkthrough() {
        if (BuildConfig.DEMO || !simpleMode || !connected || !hasWindowFocus() || isFinishing) return
        val ui = getSharedPreferences("gadget_ui", MODE_PRIVATE)
        if (ui.getBoolean("walkthrough_done", false)) return
        if (controls?.isShowing == true) return
        ui.edit().putBoolean("walkthrough_done", true).apply()
        walkthroughStep(0)
    }

    private fun walkthroughStep(step: Int) {
        val titles = arrayOf("Talk to Muse", "Navigate", "Shortcuts")
        val bodies = arrayOf(
            "Hold the side button to speak; release to send.\nTap to lock or wake.",
            "Swipe left for Today, right for chat.\nSwipe up for controls.",
            "Hold the side button and turn the wheel for volume.\nTurn the R1 over to tumble.")
        if (step !in titles.indices) return
        val builder = MuseAlertDialogBuilder(this).setTitle(titles[step]).setMessage(bodies[step])
        builder.setPositiveButton(if (step == titles.lastIndex) "Done" else "Next") { _, _ ->
            if (step < titles.lastIndex) walkthroughStep(step + 1)
        }
        if (step < titles.lastIndex) builder.setNegativeButton("Skip", null)
        controls = builder.show()
    }

    private fun showTextSizeSettings() {
        val values = ReadingSettings.sizes
        val current = ReadingSettings.size(this)
        val labels = values.map { "${it.toInt()} sp" }.toTypedArray()
        controls = MuseAlertDialogBuilder(this)
            .setTitle(UiText.text(this, "글자 크기", "文字サイズ", "Text size"))
            .setSingleChoiceItems(labels, values.indexOfFirst { it == current }) { d, index ->
                getSharedPreferences("reading", MODE_PRIVATE).edit().putFloat("size", values[index]).apply()
                screen.refreshTextSize()
                if (hasConversation) renderConversation()
                screen.refreshSettings()
                d.dismiss()
            }.setNegativeButton(tr("닫기"), null).show()
    }

    private fun showReadingSettings() {
        controls = MuseAlertDialogBuilder(this).setTitle(UiText.text(this, "읽기·음성 설정", "文字・音声設定", "Reading & voice"))
            .setItems(arrayOf(UiText.text(this, "글자 크기", "文字サイズ", "Text size"), UiText.text(this, "음성 속도", "音声速度", "Voice speed"))) { _, choice ->
                if (choice == 0) { showTextSizeSettings(); return@setItems }
                val values = ReadingSettings.speeds
                val current = ReadingSettings.speed(this)
                val labels = values.map { "${it}×" }.toTypedArray()
                controls = MuseAlertDialogBuilder(this).setTitle(UiText.text(this, "음성 속도", "音声速度", "Voice speed"))
                    .setSingleChoiceItems(labels, values.indexOfFirst { it == current }) { d, index ->
                        getSharedPreferences("reading", MODE_PRIVATE).edit().putFloat("speed", values[index]).apply()
                        speech.stop()
                        d.dismiss()
                    }.setNegativeButton(tr("닫기"), null).show()
            }.setNegativeButton(tr("닫기"), null).show()
    }

    private fun refreshLanguageControls() {
        refreshBatteryStatus()
        refreshFunStatus()
        refreshQuickControls()
        conversationButton.text = tr("대화"); modeButton.text = tr("통역")
        settingsButton.contentDescription=funText("설정","設定","Settings")
        displayLanguageButton.text = "${UiText.language(this).flag} ⌄"
        displayLanguageButton.contentDescription = tr("표시 언어")
        displayLanguageButton.isEnabled = !recording && !sending && !continuous
        paintButton(displayLanguageButton, false)
        languageRow.visibility = if (languageMode.interpreting) View.VISIBLE else View.GONE
        inputButton.text = "${tr(languageMode.input.label)} ⌄"
        inputButton.contentDescription = "입력 언어: ${languageMode.input.label}"
        targetButton.text = "${tr(languageMode.target.label)} ⌄"
        targetButton.contentDescription = "번역 언어: ${languageMode.target.label}"
        targetButton.visibility = if (languageMode.interpreting) View.VISIBLE else View.GONE
        swapButton.visibility = targetButton.visibility
        listOf(conversationButton, modeButton, inputButton, targetButton, swapButton).forEach { it.isEnabled = !recording && !sending && !continuous }
        continuousButton.visibility = if (languageMode.interpreting) View.VISIBLE else View.INVISIBLE
        continuousButton.isEnabled = continuous || (!recording && !sending)
        continuousButton.text = if (continuous) { if (recording) "● 듣는 중 · 중지" else "■ 중지" } else "▶ 연속 통역"
        continuousButton.text = tr(continuousButton.text.toString())
        continuousButton.contentDescription = if (continuous) "연속 통역 중지" else "연속 통역 시작"
        continuousButton.contentDescription = tr(continuousButton.contentDescription.toString())
        swapButton.text = "⇄"
        swapButton.contentDescription = "입력 언어와 번역 언어 교환"
        paintButton(conversationButton, !languageMode.interpreting)
        paintButton(modeButton, languageMode.interpreting)
        paintButton(inputButton, false); paintButton(targetButton, false); paintButton(swapButton, false)
        paintButton(continuousButton, continuous)
    }

    private fun startContinuous() {
        if (!languageMode.interpreting || recording || sending || !historyLoaded) return
        if (!connected || store.elevenLabs() == null) { screen.showNotice("Muse와 ElevenLabs 연결을 확인하세요."); return }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1); return
        }
        speech.stop()
        continuous = true
        startCapture(true)
        if (!recording) { continuous = false; refreshLanguageControls() }
    }

    private fun scheduleListening() {
        resumeListening?.cancel()
        resumeListening = scope.launch {
            delay(500) // Let speaker playback and its room echo settle.
            if (continuous && foreground === this@MainActivity && connected && !sending && !recording && !speech.hasPlayback) {
                startCapture(true)
                if (!recording) { continuous = false; refreshLanguageControls() }
            }
        }
    }

    private fun stopContinuous(reconnect: Boolean = true) {
        if (!continuous) return
        continuous = false; resumeListening?.cancel(); resumeListening = null
        val pending = sending
        sendJob?.cancel(); sendJob = null
        finishRecording(false); speech.stop(); turn++; activeTurn = null
        sending = false; transcriptPending = false; turnTimeout?.cancel(); connection?.finishTurn()
        endBriefingRequest("Briefing interrupted. Pull down or tap to retry.")
        releaseScreenAwake()
        if (pending) { disconnect(); if (reconnect && foreground === this) connect() }
        updateStatus("연속 통역 중지")
    }

    private fun saveLanguageMode() {
        languagePreferences.edit().putBoolean("interpreting", languageMode.interpreting)
            .putString("input", languageMode.input.name).putString("target", languageMode.target.name).apply()
        refreshLanguageControls()
    }

    private fun chooseLanguage(target: Boolean) {
        if (store.elevenLabs() == null) { screen.showNotice("ElevenLabs 등록이 필요합니다."); return }
        val languages = InputLanguage.entries.filter { !target || it != InputLanguage.AUTO }
        languageDialog = MuseAlertDialogBuilder(this).setTitle(tr(if (target) "번역할 언어" else "말하는 언어"))
            .setItems(languages.map { tr(it.label) }.toTypedArray()) { _, which ->
                languageMode = if (target) languageMode.copy(target = languages[which]) else languageMode.copy(input = languages[which])
                saveLanguageMode()
            }.setNegativeButton(tr("닫기"), null).show()
    }

    private fun loadHistory() {
        if (historyLoaded || historyLoad?.isActive == true) return
        historyLoad = scope.launch {
            try {
                history.addAll(historyStore.load())
                latestBriefing = briefingStore.load()
                screen.setBriefing(latestBriefing, loading = false)
                historyLoaded = true
                sendPendingPhoto()
                if (hasConversation) { renderConversation(); screen.jumpToLatest() }
                screen.setHistoryState(hasConversation, !recording && !sending)
                offerPendingShare()
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) {
                // A corrupt file must not wedge every input path: set it aside and start fresh.
                if (historyStore.quarantine()) {
                    historyLoaded = true
                    updateStatus("HISTORY RESET")
                    screen.showNotice("Display history was corrupted and set aside.\n\nA fresh history starts now.")
                    screen.setHistoryState(false, true)
                    offerPendingShare()
                } else {
                    updateStatus("HISTORY UNAVAILABLE")
                    screen.showNotice("Couldn't open display history. Reopen Muse to try again.")
                }
            }
        }
    }

    private fun enterFullscreen() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.apply {
                systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsets.Type.systemBars())
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enterFullscreen()
    }

    private fun updateStatus(value: String) {
        screen.setState(value)
        refreshLanguageControls()
        screen.setHistoryState(hasConversation, historyLoaded && !recording && !sending && !continuous)
    }

    private fun confirmClearHistory() {
        if (!historyLoaded || !hasConversation || continuous || recording || sending ||
            controls?.isShowing == true || clearDialog?.isShowing == true) return
        clearDialog = MuseAlertDialogBuilder(this)
            .setTitle(tr("Clear display history?"))
            .setMessage(tr("Clears history on this R1 only. Your Muse account keeps it."))
            .setNegativeButton(tr("Cancel"), null)
            .setPositiveButton(tr("Clear")) { _, _ ->
                if (recording || sending) return@setPositiveButton
                speech.stop()
                transcriptFetch?.cancel()
                transcriptPending = false
                turn++
                activeTurn = null
                history.clear()
                historyStore.save(history)
                screen.message.text = ""
                screen.showIdle()
                screen.setHistoryState(false, false)
            }
            .show()
    }

    private fun showControls() {
        if (continuous || recording || controls?.isShowing == true || clearDialog?.isShowing == true) return
        val paired = store.credentials() != null
        controls = MuseAlertDialogBuilder(this)
            .setTitle(tr("Device controls"))
            .setItems(arrayOf(if (paired) "Reconnect to Muse" else "Pair with Muse", "Android settings",
                "Return to idle", "Show conversation", "Side button settings",
                funText("Muse 다시 페어링", "Museと再ペアリング", "Pair with Muse again"),
                if (simpleMode) "Show all features" else "Simple mode").map(::tr).toTypedArray()) { _, item ->
                when (item) {
                    0 -> if (paired) { disconnect(); connect() } else startPairing()
                    1 -> startActivity(Intent(Settings.ACTION_SETTINGS))
                    2 -> screen.showIdle()
                    3 -> if (hasConversation) renderConversation()
                    4 -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    5 -> { disconnect();repairPairingRequested=true;startPairing() }
                    6 -> { getSharedPreferences("gadget_ui", MODE_PRIVATE).edit().putBoolean("simple", !simpleMode).apply(); recreate() }
                }
            }
            .setNegativeButton(tr("Back to Muse"), null)
            .show()
    }

    private fun renderConversation() {
        screen.showConversation(history, transcriptPending)
        screen.setHistoryState(hasConversation, historyLoaded && !recording && !sending && !continuous)
    }

    /** Speak a finished message in Muse's own voice, or Android's if Muse has no audio for it. */
    private fun speakInMuseVoice(id: String, text: String) {
        // On a call Muse is already speaking these words in the call's own audio; reading them out again would talk over it.
        if (callVoice) return
        val link = connection
        scope.launch {
            val mp3 = if (link == null) null else withContext(Dispatchers.IO) { runCatching { link.voiceMp3(id) }.getOrNull() }
            if (replySpeechStopped || recording || callVoice) return@launch
            when (VoiceFallback.voice(museAudio = mp3 != null && mp3.size > 200, systemVoice = systemVoiceFallback)) {
                VoiceFallback.Voice.MUSE -> {
                    val file = withContext(Dispatchers.IO) {
                        cacheDir.listFiles { f -> f.name.startsWith("muse-voice-") }?.forEach { it.delete() }
                        java.io.File(cacheDir, "muse-voice-${System.currentTimeMillis()}.mp3").also { it.writeBytes(mp3!!) }
                    }
                    speech.playFile(file)
                }
                VoiceFallback.Voice.SYSTEM -> speech.speak(text, replyLanguage())
                VoiceFallback.Voice.NONE -> {} // shown, not read
            }
        }
    }

    /**
     * A Muse message this gadget did not ask for. Proactive messages are shown and spoken, and so are
     * answers to this gadget's own turns. Answers to messages typed on the phone or the web stay silent
     * and show up in the conversation only.
     */
    private var connectedAt = 0L
    private var gadgetTurnAt = 0L
    private var lastOwnTurnAt = 0L
    private val callRecord = CallRecord()
    /** On a live call made from this device, or within [tailMs] of its end, when the last words are still arriving. */
    private fun ownCall(tailMs: Long) = inCall || (callEndedAt != 0L && android.os.SystemClock.elapsedRealtime() - callEndedAt < tailMs)
    /** What the owner said on a call, as Muse heard it: the other half of the call's written record. */
    private fun receiveCallUser(id: String, text: String) {
        // A line already shown before the app was restarted comes back if Muse replays the chat.
        if (!callRecord.knows(id) && !firstTime("said-$id")) return
        callRecord.said(id, text, android.os.SystemClock.elapsedRealtime(), history, activeTurn)
        historyStore.save(history)
        renderConversation()
    }
    private var callLink: dev.cameronpak.muser1.transport.VoiceLink? = null
    private var callJob: Job? = null
    private val inCall get() = callJob?.isActive == true
    private var callEndedAt = 0L
    /** A call is under way or ended moments ago: its last words may still be arriving as messages. */
    private val callVoice get() = inCall || (callEndedAt != 0L && android.os.SystemClock.elapsedRealtime() - callEndedAt < 15_000) ||
        (gadgetTurnAt != 0L && android.os.SystemClock.elapsedRealtime() - gadgetTurnAt < 45_000)   // the phone link speaks its own reply
    private fun startCall() {
        val link = connection
        when {
            inCall -> return
            link == null || !connected || link.viaTunnel -> { screen.flashPill(if (gadgetReady) "Live calls need Wi-Fi" else "Not connected to Muse", 4000); return }
            recording || sending -> { screen.flashPill("Busy. Try again in a moment"); return }
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED -> { screen.flashPill("The microphone is not allowed"); return }
        }
        speech.stop(); stayAwake()
        callRecord.begin()
        screen.flashPill("Calling Muse\u2026", 30_000)
        callJob = scope.launch {
            val reason = withContext(Dispatchers.IO) {
                val voice = link!!.voiceLink() ?: return@withContext "no_connection"
                callLink = voice
                val audio = CallAudio()
                try {
                    if (!audio.ready) return@withContext "audio_unavailable"
                    audio.start()
                    screen.voiceLevels = { floatArrayOf(audio.micLevel, audio.speakerLevel) }
                    voice.call(link.deviceId, audio,
                        onState = { state -> runOnUiThread {
                            // The screen shows a call with the states it already has: the listening badge, the speaking Muse, and rest.
                            when (state) {
                                "connected" -> { screen.flashPill("On a call. Speak", 5000); screen.refreshSettings() }
                                "listening" -> updateStatus("LISTENING")
                                "speaking" -> updateStatus("MUSE IS SPEAKING")
                                else -> updateStatus("READY")
                            }
                            stayAwake()
                        } },
                        onWords = { })
                } finally { screen.voiceLevels = null; audio.close(); voice.close(); callLink = null }
            }
            callEndedAt = android.os.SystemClock.elapsedRealtime()
            updateStatus("READY")
            android.util.Log.i("MuseR1", "voice call ended: $reason")
            screen.flashPill(when (reason) { "hung_up", "muse_ended", "quiet", "muse_closed" -> "Call ended"; "time_limit" -> "Call ended: five minute limit"; else -> "Call failed" }, 4000)
            screen.refreshSettings()
        }
    }
    private fun endCall() { callLink?.hangUp() }
    /** The side button, pressed once during a call: hang up. False when there is no call. */
    internal fun sideButtonEndsCall(): Boolean { if (!inCall) return false; endCall(); screen.hideOverlay(); screen.flashPill("Call ended", 3000); return true }
    /** The side button, pressed twice quickly: call Muse. */
    internal fun sideButtonCall() { if (simpleMode) startVideoCall() }

    /**
     * Local addition: a video call. Muse's live picture of the avatar fills the screen and its mouth moves as it
     * speaks; sound goes both ways as Opus. Half duplex, as the voice call is. A tap on the picture hangs up.
     */
    private fun startVideoCall() {
        val link = connection
        when {
            inCall -> return
            link == null || !connected || link.viaTunnel -> { screen.flashPill(if (gadgetReady) "Live calls need Wi-Fi" else "Not connected to Muse", 4000); return }
            recording || sending -> { screen.flashPill("Busy. Try again in a moment"); return }
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED -> { screen.flashPill("The microphone is not allowed"); return }
        }
        speech.stop(); stayAwake()
        callRecord.begin()
        // The call's own screen: the picture, a line that says what is happening until the picture arrives, and
        // one plain button to hang up. A tap elsewhere does nothing, so a stray touch cannot end the call.
        fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
        val view = android.view.TextureView(this)
        val note = android.widget.TextView(this).apply {
            text = tr("Calling Muse\u2026"); setTextColor(android.graphics.Color.WHITE); textSize = 18f; gravity = android.view.Gravity.CENTER
        }
        // The red round button that ends the call, with the handset-down mark phones use.
        val hangUp = android.widget.ImageView(this).apply {
            setImageResource(R.drawable.ic_call_end); scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE; setPadding(dp(9), dp(9), dp(9), dp(9))
            background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(android.graphics.Color.rgb(214, 48, 49)) }
            contentDescription = tr("End the call")
        }
        // Muse's picture over the whole screen, the avatar whole in it. It comes on white; until the first picture
        // arrives the screen is black with the line of text.
        val picture = CallLayout.picture(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
        // How long the call has lasted, beside the button; it starts with the first picture.
        val timer = android.widget.TextView(this).apply {
            setTextColor(android.graphics.Color.WHITE); textSize = 17f; text = CallLayout.timer(0); minWidth = dp(44)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            fontFeatureSettings = "tnum"
        }
        var pictureAt = 0L
        lateinit var callScreen: android.widget.FrameLayout
        val tick = object : Runnable { override fun run() {
            if (!callScreen.isAttachedToWindow) return
            timer.text = CallLayout.timer(android.os.SystemClock.elapsedRealtime() - pictureAt); timer.postDelayed(this, 500)
        } }
        hangUp.setOnClickListener {
            // The screen goes at once; the call's own goodbye to Muse finishes behind it.
            android.util.Log.i("MuseR1", "video call: end button"); endCall(); screen.hideOverlay(callScreen); screen.flashPill("Call ended", 3000)
        }
        callScreen = android.widget.FrameLayout(this).apply {
            setBackgroundColor(android.graphics.Color.BLACK); isClickable = true
            addView(view, android.widget.FrameLayout.LayoutParams(picture.width, picture.height).apply { leftMargin = picture.left; topMargin = picture.top })
            addView(note, android.widget.FrameLayout.LayoutParams(-1, -2, android.view.Gravity.CENTER))
            // One chip floating at the bottom centre: how long the call has lasted, and the button that ends it.
            addView(android.widget.LinearLayout(context).apply {
                gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(dp(18), dp(6), dp(6), dp(6))
                background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(28).toFloat(); setColor(android.graphics.Color.argb(235, 24, 24, 28)) }
                addView(timer, android.widget.LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(14) })
                addView(hangUp, android.widget.LinearLayout.LayoutParams(dp(44), dp(44)))
            }, android.widget.FrameLayout.LayoutParams(-2, -2, android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(12) })
        }
        view.surfaceTextureListener = object : android.view.TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(texture: android.graphics.SurfaceTexture, width: Int, height: Int) {
                if (inCall) return
                val surface = android.view.Surface(texture)
                callJob = scope.launch {
                    val reason = withContext(Dispatchers.IO) { runVideoCall(link!!, surface) }
                    callEndedAt = android.os.SystemClock.elapsedRealtime()
                    android.util.Log.i("MuseR1", "video call ended: $reason")
                    surface.release(); screen.hideOverlay(callScreen); updateStatus("READY")
                    // No route for the picture (a network that blocks UDP): the same conversation without it, which
                    // travels on the connection Muse already has.
                    if (reason == "no_route") { callJob = null; screen.flashPill("No picture on this network. Voice only", 5000); startCall(); return@launch }
                    if (reason != "hung_up") screen.flashPill(when (reason) { "ended", "quiet" -> "Call ended"; "time_limit" -> "Call ended: five minute limit"; else -> "Call failed" }, 4000)
                    screen.refreshSettings()
                }
            }
            override fun onSurfaceTextureSizeChanged(texture: android.graphics.SurfaceTexture, width: Int, height: Int) {}
            override fun onSurfaceTextureDestroyed(texture: android.graphics.SurfaceTexture): Boolean { android.util.Log.i("MuseR1", "video call: surface gone"); endCall(); return true }
            // The first picture is on screen: the line of text has done its job.
            override fun onSurfaceTextureUpdated(texture: android.graphics.SurfaceTexture) {
                if (note.visibility == View.VISIBLE) { note.visibility = View.GONE; callScreen.setBackgroundColor(android.graphics.Color.WHITE); pictureAt = android.os.SystemClock.elapsedRealtime(); tick.run() }
            }
        }
        screen.showOverlay(callScreen)
    }
    private suspend fun runVideoCall(link: MuseConnection, surface: android.view.Surface): String {
        val voice = link.voiceLink() ?: return "no_connection"
        callLink = voice
        val audio = CallAudio(48000)
        if (!audio.ready) { audio.close(); voice.close(); callLink = null; return "audio_unavailable" }
        val sink = VideoSink(surface); val decoder = OpusDecoder(); val encoder = OpusEncoder()
        val begun = System.currentTimeMillis()
        // Shared between the media thread and the microphone thread.
        val audibleUntil = java.util.concurrent.atomic.AtomicLong(0); val active = java.util.concurrent.atomic.AtomicLong(begun)
        val running = java.util.concurrent.atomic.AtomicBoolean(true)
        var heard = false; var why = ""
        var microphone: Thread? = null
        try {
            audio.start()
            return voice.videoCall(link.deviceId,
                onMedia = { media ->
                    microphone = Thread({
                        val silence = ByteArray(1920)
                        while (running.get()) {
                            val frame = audio.read() ?: break
                            val now = System.currentTimeMillis()
                            // Half duplex: while Muse's voice plays, and for half a second after, Muse hears silence.
                            val gated = now < audibleUntil.get() + 500
                            if (!gated && audio.micLevel > .12f) active.set(now)
                            encoder.encode(if (gated) silence else frame) { packet -> media.sendAudio(packet, OpusEncoder.samples(packet)) }
                        }
                    }, "muse-call-microphone").also { it.start() }
                },
                onVideo = { unit -> sink.write(unit) },
                onAudio = { packet ->
                    val pcm = decoder.decode(packet)
                    if (pcm.isNotEmpty()) {
                        val now = System.currentTimeMillis()
                        var sum = 0.0; var i = 0
                        while (i + 1 < pcm.size) { val v = (pcm[i].toInt() and 0xff) or (pcm[i + 1].toInt() shl 8); sum += v.toDouble() * v; i += 2 }
                        if (Math.sqrt(sum / (pcm.size / 2)) > 60) { heard = true; active.set(now); audibleUntil.set(maxOf(audibleUntil.get(), now) + pcm.size / 96) }   // 96 bytes a millisecond
                        if (heard) audio.play(pcm)
                    }
                },
                over = {
                    val now = System.currentTimeMillis()
                    when { now - active.get() > 45_000 -> { why = "quiet"; true }; now - begun > 300_000 -> { why = "time_limit"; true }; else -> false }
                }).let { if (it == "ended") why.ifEmpty { it } else it }
        } finally {
            running.set(false)
            android.util.Log.i("MuseR1", "video call: shown=${sink.shown} size=${sink.width}x${sink.height}")
            audio.close(); runCatching { microphone?.join(500) }
            encoder.close(); decoder.close(); sink.close(); voice.close(); callLink = null
        }
    }

    /**
     * The owner removed this device in the Muse app. As the SDK's gadgets do, forget the pairing and the
     * owner's data kept here: history, avatar, pictures and unsent notes. The SDK token stays for pairing again.
     */
    private fun forgetPairing() {
        if (store.credentials() == null) return
        disconnect()
        store.forgetDevice()
        spaceLookup?.results?.complete(null)
        spaceLookup = null
        spaceLookupStatus = null
        spaceOpenJob?.cancel()
        getSharedPreferences("spaces", MODE_PRIVATE).edit().clear().apply()
        SpaceFiles.forgetAll(this)
        spacesPanel?.let { screen.hideOverlay(it) }
        activeTurn = null; history.clear(); historyStore.save(history)
        listOf(java.io.File(filesDir, "avatar"), notesDir, mediaDir).forEach { dir -> dir.listFiles()?.forEach { it.delete() } }
        getSharedPreferences("avatar_sync", MODE_PRIVATE).edit().clear().apply()
        screen.message.text = ""; screen.refreshAvatar(); screen.showIdle()
        screen.showNotice("Muse removed this device. Pair it again from the Muse app.")
    }
    private var lastOwnSendAt = 0L // the three turn-sends mark this
    private var lastForeignUserAt = 0L // a user question arrived that this gadget did not send
    private var lastForeignUserSeq = 0L // its chat sequence: the latest question before an answer helps fallback ordering
    private var lastOwnUserSeq = 0L // this device's question sequence, once the echo arrives
    // Acknowledged / own-device user IDs, kept across reconnects and app restarts.
    private val ownUserTurnIds: LinkedHashSet<String> by lazy {
        LinkedHashSet<String>().apply {
            addAll(getSharedPreferences("own_turns", MODE_PRIVATE).getString("ids", "").orEmpty().split(',').filter { it.isNotBlank() })
        }
    }
    private val LONG_ANSWER = 260 // characters; past this the answer opens as a bubble to read
    private fun rememberOwnTurnId(id: String) {
        if (id.isBlank()) return
        ownUserTurnIds.remove(id)
        ownUserTurnIds.add(id)
        while (ownUserTurnIds.size > 128) {
            val it = ownUserTurnIds.iterator()
            it.next()
            it.remove()
        }
        getSharedPreferences("own_turns", MODE_PRIVATE).edit().putString("ids", ownUserTurnIds.joinToString(",")).apply()
    }
    /** A user question visible on the account stream, classified by protocol device_id and turn ack. */
    private fun noteUserMessage(id: String, seq: Long, own: Boolean) {
        if (own) {
            rememberOwnTurnId(id)
            if (seq > 0) lastOwnUserSeq = seq
            return
        }
        lastForeignUserAt = android.os.SystemClock.elapsedRealtime()
        if (seq > 0) lastForeignUserSeq = seq
    }
    private fun receiveOutside(id: String, text: String, candidate: OutsideRouting.Candidate, afterWake: Boolean = false) {
        // Ownership comes from the protocol provenance fields (chat_context.device_id,
        // reply_to_message_id, metadata.proactive_reply_to_message_id, metadata.root_message_execution_id).
        val resolved = candidate.copy(
            ownTurn = candidate.ownTurn || (candidate.parent.isNotBlank() && (candidate.parent in ownUserTurnIds || connection?.isOwnTurnMessage(candidate.parent) == true)),
            ownProactiveParent = candidate.ownProactiveParent || (candidate.proactiveParent.isNotBlank() && candidate.proactiveParent in ownUserTurnIds),
        )
        val proactive = resolved.parent.isBlank()
        val followUp = resolved.parent.isNotBlank() && lastOwnTurnAt != 0L &&
            android.os.SystemClock.elapsedRealtime() - lastOwnTurnAt < followUpWindowMinutes() * 60_000
        // What is said on a call also arrives here as messages. They are kept as the call's written record, without the fuss of news.
        val unprompted = (proactive || followUp) && !callVoice
        val speak = OutsideRouting.shouldSpeak(
            candidate = resolved,
            seen = OutsideRouting.Seen(lastForeignUserSeq, lastOwnUserSeq, lastForeignUserAt.takeIf { it > 0 }),
            nowMs = android.os.SystemClock.elapsedRealtime(),
        )
        // Screen dark: light it first, and show the message once the Muse is back on screen
        // (shown at once, the waking screen wipes it).
        if (asleepLink && speak && !afterWake) { wakeScreen(); screen.postDelayed({ receiveOutside(id, text, resolved, true) }, 1500); return }
        val seen = getSharedPreferences("outside_messages", MODE_PRIVATE)
        val known = seen.getString("ids", "").orEmpty().split(',').filter { it.isNotBlank() }
        if (id in known) return
        // Anything that arrives in the first seconds of a connection is backlog, not news.
        if (android.os.SystemClock.elapsedRealtime() - connectedAt < 4000) return
        if (recording) return
        @Suppress("NAME_SHADOWING") val text = takeInlinePictures(text)
        if (text.isBlank()) return
        // Only a message that will actually be delivered counts as seen; dropped ones stay eligible for redelivery.
        seen.edit().putString("ids", (known + id).takeLast(60).joinToString(",")).apply()
        if (!speak) {
            // Strict ownership: foreign or unverified conversations are not this gadget's. Nothing is stored, shown or spoken.
            return
        }
        if (unprompted) wakeScreen()
        val previousTurn = (resolved.parent.isNotBlank() && connection?.isFromPreviousTurn(resolved.parent) == true) ||
            (resolved.proactiveParent.isNotBlank() && connection?.isFromPreviousTurn(resolved.proactiveParent) == true)
        if (activeTurn != null && OutsideRouting.joinsCurrentTurn(speak, sending, previousTurn)) {
            // A turn is open and Muse has answered in a message of its own (it often says "give me a
            // sec", looks something up, then answers separately). That is the reply: finish the turn with it.
            // Foreign answers and answers to an older turn stay in their own place below.
            receiveReply(id, text, true)
            return
        }
        stayAwake()
        // On a call made here, Muse's answer goes under what the owner has just said rather than in a turn of its own.
        val turn = (if (ownCall(15_000)) callRecord.turnForAnswer(android.os.SystemClock.elapsedRealtime()) else null) ?: ConversationTurn().also { history.add(it) }
        turn.replies[id] = text
        historyStore.save(history)
        if (unprompted) { screen.nextTag = "NEW FROM MUSE"; MuseTheme.haptic(screen, MuseTheme.Haptic.WARN) }
        renderConversation()
        if (unprompted && simpleMode && text.length > LONG_ANSWER) screen.post { screen.openAnswer() }
        if (unprompted && museVoice && !unpromptedMuted) { replySpeechStopped = false; museVoiceSpoken.add(id); speakInMuseVoice(id, text) }
    }

    // What the web chat shows besides text, such as what Muse is doing, its browser tasks and result cards.
    private fun firstTime(key: String): Boolean {
        val seen = getSharedPreferences("outside_messages", MODE_PRIVATE)
        val known = seen.getString("ids", "").orEmpty().split(',').filter { it.isNotBlank() }
        if (key in known) return false
        seen.edit().putString("ids", (known + key).takeLast(60).joinToString(",")).apply()
        return true
    }
    private fun addToChat(key: String, text: String) {
        val turn = history.lastOrNull() ?: ConversationTurn().also { history.add(it) }
        turn.replies[key] = text
        historyStore.save(history); renderConversation()
    }

    // The gadget-app service. One running app, the app.*/files.* commands, the launcher.
    private val appsEnabled: Boolean
        get() = getSharedPreferences("gadget_ui", MODE_PRIVATE).getBoolean("apps_enabled", true)
    private val gadgetApps: dev.cameronpak.muser1.gadgetapps.GadgetAppService by lazy {
        val board = dev.cameronpak.muser1.gadgetapps.GadgetValidator.Board(
            width = 480, height = 640, touch = true,
            buttons = setOf(dev.cameronpak.muser1.gadgetapps.Gadget.BUTTON_PRIMARY), knob = true)
        dev.cameronpak.muser1.gadgetapps.GadgetAppService(applicationContext, board, gadgetAppListener)
    }
    private var appOverlay: android.view.ViewGroup? = null
    private var sideButtonAppControl = false
    private val sideButtonAppExit = Runnable {
        if (sideButtonAppControl && gadgetApps.isRunning) {
            gadgetApps.stopFromUiAfterButton(
                dev.cameronpak.muser1.gadgetapps.Gadget.BUTTON_PRIMARY,
                dev.cameronpak.muser1.gadgetapps.Gadget.STOP_USER,
            )
        }
    }


    private val gadgetAppListener = object : dev.cameronpak.muser1.gadgetapps.GadgetAppService.Listener {
        override fun showAppView(view: android.view.ViewGroup, title: String) {
            wakeScreen(); stayAwake(); screen.setLocked(false)
            view.setOnTouchListener { _, event -> gadgetApps.onTouch(event).let { false } }
            screen.showOverlay(view)
            appOverlay = view
        }

        override fun onAppStopped(name: String, reason: Int, message: String?) {
            appOverlay = null
            if (::screen.isInitialized && screen.parent != null) screen.hideOverlay()
            val stopped = message
            screen.flashPill(if (stopped != null) "APP STOPPED" else "$name closed", 4000)
            screen.refreshSettings()
        }

        override fun onLog(line: String) { android.util.Log.i("MuseR1", "app: " + line.take(180)) }

        override fun keepAwake(on: Boolean) {
            // sys_keep_awake holds the screen while an app wants it, up to a fixed ceiling.
            if (on) stayAwake() else releaseScreenAwake()
        }

        override fun brightness(percent: Int) {
            if (percent in 1..100) setBrightness(percent / 100f)
            else setBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
        }

        override fun setLinkState(up: Boolean, notifyApp: Boolean) { gadgetApps.setLinkState(up) }
        override fun requestFileRead(app: String, path: String, offset: Int, maxBytes: Int, opId: Int) {
            scope.launch {
                val link = connection
                val vmPath = if (path.startsWith("~/")) {
                    "workspace/gadgets/${path.removePrefix("~/")}"
                } else {
                    "workspace/gadgets/apps/$app/$path"
                }
                var fetchFailed = false
                val bytes = if (link != null && connected) try {
                    withContext(Dispatchers.IO) { link.file(vmPath, 8 * 1024 * 1024) }
                } catch (failure: Exception) {
                    fetchFailed = true
                    android.util.Log.w("MuseR1", "gadget file read failed", failure)
                    null
                } else null
                when {
                    fetchFailed -> gadgetApps.completeOp(opId, dev.cameronpak.muser1.gadgetapps.Gadget.ERR_FAILED)
                    bytes == null -> gadgetApps.completeOp(opId,
                        if (link == null || !connected) dev.cameronpak.muser1.gadgetapps.Gadget.ERR_OFFLINE
                        else dev.cameronpak.muser1.gadgetapps.Gadget.ERR_NOT_FOUND)
                    offset >= bytes.size -> gadgetApps.completeOp(opId, 0, byteArrayOf())
                    else -> {
                        val end = (offset.toLong() + maxBytes).coerceAtMost(bytes.size.toLong()).toInt()
                        val chunk = bytes.copyOfRange(offset, end)
                        gadgetApps.completeOp(opId, chunk.size, chunk)
                    }
                }
            }
        }

        override fun requestStateSave(app: String, name: String, data: ByteArray, opId: Int) {
            scope.launch {
                val link = connection
                var saveFailed = false
                val okToVm = if (link != null && connected) try {
                    withContext(Dispatchers.IO) { link.putFile("workspace/gadgets/devices/r1/state/$app/$name", data) }
                } catch (failure: Exception) {
                    saveFailed = true
                    android.util.Log.w("MuseR1", "gadget state save failed", failure)
                    false
                } else false
                gadgetApps.completeOp(opId, when {
                    okToVm || !connected -> 0
                    saveFailed -> dev.cameronpak.muser1.gadgetapps.Gadget.ERR_FAILED
                    else -> dev.cameronpak.muser1.gadgetapps.Gadget.ERR_OFFLINE
                })
            }
        }

        override fun requestStateLoad(app: String, name: String, maxBytes: Int, opId: Int) {
            scope.launch {
                val link = connection
                var fetchFailed = false
                val bytes = if (link != null && connected) try {
                    withContext(Dispatchers.IO) {
                        link.file("workspace/gadgets/devices/r1/state/$app/$name", maxBytes + 1)
                    }
                } catch (failure: Exception) {
                    fetchFailed = true
                    android.util.Log.w("MuseR1", "gadget state load failed", failure)
                    null
                } else null
                when {
                    fetchFailed -> gadgetApps.completeOp(opId, dev.cameronpak.muser1.gadgetapps.Gadget.ERR_FAILED)
                    bytes != null && bytes.size > maxBytes -> gadgetApps.completeOp(opId, dev.cameronpak.muser1.gadgetapps.Gadget.ERR_TOO_LARGE)
                    bytes != null -> gadgetApps.completeOp(opId, bytes.size, bytes)
                    else -> {
                        val local = try {
                            gadgetApps.store.loadState(app, name)
                        } catch (failure: dev.cameronpak.muser1.gadgetapps.GadgetAppStore.StoreException) {
                            android.util.Log.w("MuseR1", "local gadget state could not be read", failure)
                            gadgetApps.completeOp(opId, dev.cameronpak.muser1.gadgetapps.Gadget.ERR_FAILED)
                            return@launch
                        }
                        when {
                            local == null -> gadgetApps.completeOp(opId, dev.cameronpak.muser1.gadgetapps.Gadget.ERR_NOT_FOUND)
                            local.size > maxBytes -> gadgetApps.completeOp(opId, dev.cameronpak.muser1.gadgetapps.Gadget.ERR_TOO_LARGE)
                            else -> gadgetApps.completeOp(opId, local.size, local)
                        }
                    }
                }
            }
        }

        override fun requestChatSend(app: String, text: String, opId: Int) {
            // A gadget app's message goes through the normal turn path: shown in the chat, tracked
            // for its reply, shown and spoken, and never racing a turn that is already open.
            val link = connection
            if (link == null || !connected) { gadgetApps.completeOp(opId, dev.cameronpak.muser1.gadgetapps.Gadget.ERR_OFFLINE); return }
            if (!historyLoaded || recording || sending) { gadgetApps.completeOp(opId, dev.cameronpak.muser1.gadgetapps.Gadget.ERR_BUSY); return }
            sendTypedMessage(text, plainConversation = true) { ok ->
                gadgetApps.completeOp(opId, if (ok) 0 else dev.cameronpak.muser1.gadgetapps.Gadget.ERR_OFFLINE)
            }
        }

        override fun chatMessages(): List<dev.cameronpak.muser1.gadgetapps.GadgetHost.ChatMessage> {
            return history.takeLast(8).mapIndexed { index, turn ->
                dev.cameronpak.muser1.gadgetapps.GadgetHost.ChatMessage(
                    id = history.size - history.takeLast(8).size + index,
                    role = if (turn.user == null) dev.cameronpak.muser1.gadgetapps.Gadget.ROLE_MUSE else dev.cameronpak.muser1.gadgetapps.Gadget.ROLE_USER,
                    text = ((turn.user ?: "") + "\n" + turn.replies.values.joinToString("\n")).take(4096),
                    done = true,
                )
            }
        }

        override fun museMode(): Int = when {
            recording -> dev.cameronpak.muser1.gadgetapps.Gadget.MUSE_LISTENING
            sending || museBusy -> dev.cameronpak.muser1.gadgetapps.Gadget.MUSE_THINKING
            speech.hasPlayback -> dev.cameronpak.muser1.gadgetapps.Gadget.MUSE_SPEAKING
            else -> dev.cameronpak.muser1.gadgetapps.Gadget.MUSE_IDLE
        }

        override fun museCaption(): String = lastTranscript.orEmpty().take(4096)
    }

    private var lastTranscript: String? = null

    /** device.guide's structured capabilities: only what this build really serves. */
    private fun capabilitiesJson(): org.json.JSONObject {
        val wasm = org.json.JSONObject()
            .put("enabled", appsEnabled)
            .put("api", dev.cameronpak.muser1.gadgetapps.GadgetApi.V1_3.version)
            .put("api_parts", dev.cameronpak.muser1.gadgetapps.GadgetApi.V1_3.apiParts)
            .put("api_command", "app.api")
            .put("budget_kb", dev.cameronpak.muser1.gadgetapps.GadgetApi.V1_3.limits.budgetBytes / 1024)
            .put("device_dir", "workspace/gadgets/apps")
        val board = org.json.JSONObject()
            .put("width", 480).put("height", 640).put("round", false)
            .put("touch", true).put("buttons", org.json.JSONArray().put("primary"))
            .put("exit_hold", "primary")
        return org.json.JSONObject().put("board", board).put("devices", org.json.JSONArray()).put("wasm", wasm)
    }

    /** The Markdown guide Muse can read for this device. */
    private val deviceGuide: String
        get() = """
# Rabbit r1

A pocket gadget with a 2.9 inch portrait touchscreen (480 by 640), a speaker, a microphone, a side
button and a scroll wheel.

## Spaces

${SpaceLookup.authoringGuide}

${if (appsEnabled) gadgetAppGuide else ""}
Alarms and timers: this device has its own. Use clock.set_timer and clock.set_alarm; they ring on
the device even with its screen off.

Cards: this device shows full-screen cards the way a Muse Charm does. When the owner asks about the
weather, call display.show_weather as well as answering in words. When they ask for a game's score
or result, call display.show_score. For a short briefing or reminder worth a glance (tonight's
plan, a heads-up), call display.show_card. display.show_briefing fills the Today's Briefing page.
Keep the spoken answer short when a card carries the facts. These cards work while an app is not
running.
""".trim()

    private val gadgetAppGuide = """
## Gadget apps

This device runs small WebAssembly apps you write (API 1.3, module "gadget"). Save gadget.h,
build.py and hello.c from the SDK into ~/gadget-sdk/, build the app on your VM, then:

1. files.put with {"path": "...", "name": "apps/<id>.wasm"} to stage the module here (256 KB max).
2. app.install with {"path": "apps/<id>.wasm", "id": "<id>"} to keep it in the launcher.
3. app.run with {"id": "<id>"} to run an installed app, or {"path": "workspace/gadgets/apps/<id>"} to run a VM app directly.
   app.stop brings the face back.
4. app.status and app.logs tell you what happened; app.api {"part": 0} fetches the machine-readable API.

The screen is 480 by 640, portrait and touch-enabled. The primary talk button's 2-second hold
closes the app; an on-screen Close control or app.stop also works. Memory budget 2 MB; 4 million
instructions per callback; 8 timers; 256 objects. Device APIs are not advertised because this
build has no registered sensors or actuators.
"""

    private fun receiveExtra(link: MuseConnection, kind: String, data: org.json.JSONObject) {
        when (kind) {
            "status" -> screen.activityNote = data.optString("text")
            // A card that could not be shown: counted once, even when Muse sends the chat again after a reconnect.
            "ignored" -> if (firstTime("ignored-" + data.optString("id"))) dev.cameronpak.muser1.transport.Unhandled.card(data.optString("kind"))
            "space" -> {
                val id = data.optString("id"); val slug = data.optString("slug"); val name = data.optString("name")
                if (slug.isNotBlank()) rememberSpaces(listOf(slug to name), front = true)
                if (id.isBlank() || slug.isBlank() || !firstTime("space-$id")) return
                if (android.os.SystemClock.elapsedRealtime() - connectedAt < 4000) return
                // The preview is a file in the workspace: keep the path after /fs/raw/, drop the version query.
                val shot = runCatching { java.net.URLDecoder.decode(data.optString("preview").substringAfter("/fs/raw/", "").substringBefore('?'), "UTF-8") }.getOrDefault("")
                scope.launch {
                    val files = if (shot.isBlank()) emptyList() else fetchPictures(link, listOf(shot))
                    kotlinx.coroutines.delay(900) // after the message it belongs to
                    addToChat("card-space-$id", (if (files.isEmpty()) "" else "[[r1_images:" + files[0].name + "]]\n") +
                        "**" + name + "**\nSpace\n[[r1_link:r1space:" + slug + "|Open]]")
                }
            }
            "browser" -> {
                val id = data.optString("id"); val title = data.optString("title"); val domain = data.optString("domain"); val url = data.optString("url")
                val done = data.optString("state") in setOf("completed", "failed", "cancelled", "canceled")
                screen.activityNote = if (done) "" else "Browser: " + domain.removePrefix("www.").ifBlank { title }
                if (!done || id.isBlank() || !firstTime("browser-$id")) return
                if (android.os.SystemClock.elapsedRealtime() - connectedAt < 4000) return // backlog, not news
                val shot = data.optString("shot").takeIf { it.startsWith("sandbox:") }?.removePrefix("sandbox:")?.trimStart('/')
                scope.launch {
                    val files = if (shot == null) emptyList() else fetchPictures(link, listOf(shot))
                    val open = if (url.startsWith("http")) "\n[[r1_link:" + url.replace("]", "%5D").replace("|", "%7C") + "|Open page]]" else ""
                    addToChat("browser-$id", (if (files.isEmpty()) "" else "[[r1_images:" + files[0].name + "]]\n") +
                        "**Browser**: " + title + (if (domain.isBlank()) "" else "\n" + domain.removePrefix("www.")) + open)
                }
            }
            "card" -> {
                val id = data.optString("id"); val text = data.optString("text")
                if (id.isBlank() || text.isBlank() || !firstTime("card-$id")) return
                if (android.os.SystemClock.elapsedRealtime() - connectedAt < 4000) return
                val hotels = data.optJSONObject("hotels")
                if (hotels == null) { screen.postDelayed({ addToChat("card-$id", text) }, 900); return } // after the message it belongs to
                scope.launch {
                    // Fetch each hotel's picture (public https addresses Muse sent), then draw the card.
                    val rows = hotels.optJSONArray("rows")
                    withContext(Dispatchers.IO) {
                        for (i in 0 until minOf(rows?.length() ?: 0, 8)) { val row = rows!!.optJSONObject(i) ?: continue
                            val address = row.optString("image"); row.remove("image")
                            if (!address.startsWith("https://")) continue
                            fetchPublicImage(address)?.let { row.put("file", it.name) }
                        }
                    }
                    delay(600)
                    // Render cap: the card draws one row per entry, so keep the encoded list bounded.
                    rows?.let { list -> val shown = org.json.JSONArray(); for (i in 0 until minOf(list.length(), 8)) shown.put(list.optJSONObject(i)); hotels.put("rows", shown) }
                    addToChat("card-$id", "[[r1_hotels:" + android.util.Base64.encodeToString(hotels.toString().toByteArray(), android.util.Base64.NO_WRAP or android.util.Base64.URL_SAFE) + "]]")
                }
            }
        }
    }
    // Muse sets this device's own alarms and timers through the clock.* gadget commands.
    private var cachedCardPicture: Pair<String, android.graphics.Bitmap>? = null
    private suspend fun cardPicture(): android.graphics.Bitmap? {
        val file = AvatarSync.still(this) ?: return null
        val key = "${file.path}:${file.lastModified()}"
        cachedCardPicture?.let { if (it.first == key) return it.second }
        val decoded = withContext(Dispatchers.IO) { runCatching { android.graphics.BitmapFactory.decodeFile(file.path) }.getOrNull() }
        if (decoded != null) cachedCardPicture = key to decoded
        return decoded
    }
    /** A full-screen answer card (weather, score, briefing), also kept in the chat as a line of text. */
    private fun showAnswerCard(kind: String, params: org.json.JSONObject, key: String) {
        wakeScreen(); stayAwake(); screen.setLocked(false)
        fun word(name: String) = params.optString(name).let { if (it == "null") "" else it.trim() }
        addToChat("card-$key", when (kind) {
            "weather" -> "**Weather**" + (if (word("location").isBlank()) "" else ": " + word("location")) + "\n" + listOf(word("condition"), word("temperature") + "°",
                word("rain_percent").takeIf { it.isNotBlank() }?.let { "$it% rain" }.orEmpty(), word("wind")).filter { it.isNotBlank() && it != "°" }.joinToString(" · ")
            "score" -> "**" + listOf(word("league"), word("status")).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "Score" } + "**\n" +
                word("away_team") + " " + word("away_score") + " · " + word("home_team") + " " + word("home_score") + (if (word("detail").isBlank()) "" else "\n" + word("detail"))
            else -> "**" + word("title") + "**" + (if (word("label").isBlank()) "" else " · " + word("label")) + "\n" + word("body")
        })
        scope.launch {
            val picture = cardPicture()
            if (isFinishing || isDestroyed) return@launch
            screen.showOverlay(AnswerCard(this@MainActivity, kind, params, MuseTheme.accentBright(this@MainActivity), picture) { screen.hideOverlay() })
        }
    }
    // The gadget-app commands (app.* and files.*) plus device.guide's capabilities.
    private fun museCommand(link: MuseConnection, requestId: String, command: String, params: org.json.JSONObject) {
        if (command == SpaceLookup.COMMAND) {
            receiveSpaceLookup(link, requestId, params)
            return
        }
        if (command == "device.guide") {
            link.commandResult(requestId, true, org.json.JSONObject()
                .put("format", "markdown")
                .put("guide", deviceGuide)
                .put("capabilities", capabilitiesJson()))
            return
        }
        // Cards, the status line and the clock are not gadget apps. They must keep working with
        // "Run apps" switched off, and they have their own handler: museClock.
        // Without this, every display.* and clock.* call was answered "unknown command".
        if (GadgetCommands.isDeviceUi(command)) {
            museClock(link, requestId, command, params)
            return
        }
        if (!appsEnabled && command != "app.api") {
            link.commandResult(requestId, false, error = "unavailable: Run apps is switched off on the device")
            return
        }
        if (command == "app.run" || command == "app.install") {
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    if (command == "app.run" && params.optString("path").isBlank() ||
                        command == "app.install" && params.optString("path").isBlank()) {
                        gadgetApps.handle(command, params)
                    } else {
                        val path = params.optString("path").trim()
                        val local = if (command == "app.install") gadgetApps.store.readFile(path) else null
                        val bytes = local ?: run {
                            val vmPath = gadgetVmModulePath(path)
                                ?: return@withContext org.json.JSONObject()
                                    .put("ok", false).put("error", org.json.JSONObject()
                                        .put("code", "bad_path").put("message", "path must be an app folder or .wasm file under workspace/gadgets/apps"))
                            val fetchStart = android.os.SystemClock.elapsedRealtime()
                            val module = link.file(vmPath, dev.cameronpak.muser1.gadgetapps.GadgetAppStore.MAX_MODULE_BYTES + 1)
                                ?: return@withContext org.json.JSONObject()
                                    .put("ok", false).put("error", org.json.JSONObject()
                                        .put("code", "fetch_failed").put("message", "could not read $vmPath from the Muse VM"))
                            if (module.size > dev.cameronpak.muser1.gadgetapps.GadgetAppStore.MAX_MODULE_BYTES) {
                                return@withContext org.json.JSONObject()
                                    .put("ok", false).put("error", org.json.JSONObject()
                                        .put("code", "fetch_failed").put("message", "module exceeds 256 KB"))
                            }
                            if (command == "app.run") {
                                return@withContext gadgetApps.runModule(module, android.os.SystemClock.elapsedRealtime() - fetchStart)
                            }
                            module
                        }
                        if (command == "app.install") gadgetApps.installModule(bytes, params)
                        else gadgetApps.runModule(bytes)
                    }
                } ?: org.json.JSONObject().put("ok", false).put("error", org.json.JSONObject()
                    .put("code", "unknown_command").put("message", "gadget app command was not handled"))
                link.commandResult(requestId, result.optBoolean("ok"), result.optJSONObject("payload"),
                    result.optJSONObject("error")?.let { "${it.optString("code")}: ${it.optString("message")}" })
            }
            return
        }
        when (command) {
            "files.put" -> {
                val path = params.optString("path").trim()
                val name = params.optString("name").trim().ifBlank { path.substringAfterLast('/') }
                val expected = params.optString("sha256").takeIf { it.isNotBlank() }
                if (path.isBlank() || name.isBlank()) {
                    link.commandResult(requestId, false, error = "missing_param: path and name are required")
                    return
                }
                if (!gadgetApps.store.validFileName(name)) {
                    link.commandResult(requestId, false, error = "bad_name: a name is folders and a file of A-Z, a-z, 0-9, '.', '-' and '_'")
                    return
                }
                scope.launch {
                    val bytes = withContext(Dispatchers.IO) { runCatching { link.file(path) }.getOrNull() }
                    when {
                        bytes == null || bytes.isEmpty() -> link.commandResult(requestId, false, error = "fetch_failed: the device could not read $path from this VM")
                        bytes.size > 3 * 1024 * 1024 -> link.commandResult(requestId, false, error = "too_large: up to 3 MB per file")
                        else -> {
                            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
                            if (expected != null && !digest.equals(expected, ignoreCase = true)) {
                                link.commandResult(requestId, false, error = "hash_mismatch: build it again")
                            } else {
                                val saveResult = try {
                                    val replaced = gadgetApps.store.hasFile(name)
                                    val saved = gadgetApps.store.saveFile(name, bytes)
                                    Triple(saved, replaced, gadgetApps.store.freeFileBytes())
                                } catch (failure: dev.cameronpak.muser1.gadgetapps.GadgetAppStore.StoreException) {
                                    link.commandResult(requestId, false, error = "storage_error: ${failure.message ?: "gadget file could not be stored"}")
                                    return@launch
                                }
                                if (!saveResult.first) {
                                    link.commandResult(requestId, false, error = "no_space: file could not be stored within the gadget's file limit")
                                } else {
                                    link.commandResult(requestId, true, org.json.JSONObject()
                                        .put("name", name).put("bytes", bytes.size).put("sha256", digest)
                                        .put("replaced", saveResult.second).put("free_bytes", saveResult.third))
                                }
                            }
                        }
                    }
                }
            }
            "files.list" -> {
                try {
                    val files = org.json.JSONArray()
                    for (f in gadgetApps.store.listFiles()) files.put(org.json.JSONObject().put("name", f.first).put("bytes", f.second))
                    link.commandResult(requestId, true, org.json.JSONObject()
                        .put("files", files)
                        .put("files_bytes", gadgetApps.store.totalFileBytes())
                        .put("free_bytes", gadgetApps.store.freeFileBytes())
                        .put("total_bytes", dev.cameronpak.muser1.gadgetapps.GadgetAppStore.MAX_FILES_BYTES))
                } catch (failure: dev.cameronpak.muser1.gadgetapps.GadgetAppStore.StoreException) {
                    link.commandResult(requestId, false, error = "storage_error: ${failure.message ?: "gadget files are unavailable"}")
                }
            }
            "files.remove" -> {
                val name = params.optString("name")
                try {
                    val removed = gadgetApps.store.removeFile(name)
                    link.commandResult(requestId, true, org.json.JSONObject().put("removed", removed).put("free_bytes", gadgetApps.store.freeFileBytes()))
                } catch (failure: dev.cameronpak.muser1.gadgetapps.GadgetAppStore.StoreException) {
                    link.commandResult(requestId, false, error = "storage_error: ${failure.message ?: "gadget file could not be removed"}")
                }
            }
            else -> {
                val result = gadgetApps.handle(command, params)
                if (result == null) link.commandResult(requestId, false, error = "unknown command")
                else link.commandResult(requestId, result.optBoolean("ok"), result.optJSONObject("payload"),
                    result.optJSONObject("error")?.let { "${it.optString("code")}: ${it.optString("message")}" })
            }
        }
    }

    private fun gadgetVmModulePath(path: String): String? {
        val clean = path.trim().trimStart('/')
        if (clean.isBlank() || clean.contains('\\') || clean.split('/').any { it.isBlank() || it == "." || it == ".." }) return null
        if (!clean.matches(Regex("[A-Za-z0-9._/-]{1,256}"))) return null
        val rooted = when {
            clean.startsWith("workspace/gadgets/apps/") -> clean
            clean.startsWith("apps/") -> "workspace/gadgets/$clean"
            else -> return null
        }
        return if (rooted.endsWith(".wasm")) rooted else "$rooted/app.wasm"
    }

    private fun museClock(link: MuseConnection, requestId: String, command: String, params: org.json.JSONObject) {
        if (command == "device.status") {
            val status = runCatching {
                val sticky = if (!chargingKnown) registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED)) else null
                val pct = if (chargingKnown) batteryPercent else sticky?.let {
                    val scale = it.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
                    (it.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, 0) * 100 / scale).coerceIn(0, 100)
                } ?: -1
                val isCharging = if (chargingKnown) charging else (sticky?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
                DeviceStatusFormatter.build(pct, isCharging, quietMode, queuedNoteFiles().size, LocalClock.entries(this)) { LocalClock.remaining(this, it) }
            }
            status.onSuccess { link.commandResult(requestId, true, it) }
                .onFailure { link.commandResult(requestId, false, error = "status_unavailable") }
            return
        }
        if (command == "display.show_briefing") {
            val parsed = BriefingParser.fromCommandParams(params)
            if (parsed == null) {
                // Structure only: the owner's text never goes into a log.
                android.util.Log.i("MuseR1", "briefing rejected: keys=" + params.keys().asSequence().toList() +
                    " items=" + (params.opt("items")?.javaClass?.simpleName ?: "none") +
                    " headline_len=" + params.optString("headline").length)
                link.commandResult(requestId, false, error = "invalid_params: headline or items required")
                return
            }
            android.util.Log.i("MuseR1", "briefing stored: " + parsed.items.size + " items" +
                if (parsed.headline.isBlank()) ", no headline" else "")
            latestBriefing = parsed
            briefingCommandReceived = true
            scope.launch { runCatching { briefingStore.save(parsed) } }
            screen.setBriefing(parsed, loading = false, error = null)
            link.commandResult(requestId, true, org.json.JSONObject().put("saved", true))
            return
        }
        if (command.startsWith("display.show_")) {
            val kind = command.removePrefix("display.show_")
            val missing = when (kind) { "weather" -> listOf("condition", "temperature"); "score" -> listOf("away_team", "home_team", "away_score", "home_score"); else -> listOf("title", "body") }
                .filter { !params.has(it) || params.optString(it).isBlank() }
            if (missing.isNotEmpty()) { link.commandResult(requestId, false, error = "invalid_params: missing " + missing.joinToString(", ")); return }
            showAnswerCard(kind, params, requestId)
            link.commandResult(requestId, true, org.json.JSONObject().put("shown", true))
            return
        }
        if (!LocalClock.exact(this)) {
            // Android asks the owner once before an app may ring at an exact time.
            leftForCamera = true
            runCatching { startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, android.net.Uri.parse("package:$packageName"))) }
            link.commandResult(requestId, false, error = "not_allowed_yet: the device is now asking its owner to allow alarms and reminders. Ask them to switch it on, then try again.")
            return
        }
        val label = params.optString("label").take(40)
        try {
            when (command) {
                "display.draw_url" -> {
                    val address = params.optString("url")
                    if (!address.startsWith("https://")) { link.commandResult(requestId, false, error = "invalid_params: url must be an https:// address of an image"); return }
                    scope.launch {
                        val started = android.os.SystemClock.elapsedRealtime()
                        val file = withContext(Dispatchers.IO) { fetchPublicImage(address) }
                        if (file == null) { link.commandResult(requestId, false, error = "download_failed: the device could not get a picture from that address"); return@launch }
                        val dark = asleepLink
                        wakeScreen(); stayAwake()
                        keepPictures("images-$requestId", listOf(file))
                        screen.postDelayed({ screen.showPictures(listOf(file), 120_000) }, if (dark) 1500L else 0L)
                        link.commandResult(requestId, true, org.json.JSONObject().put("bytes", file.length()).put("download_ms", android.os.SystemClock.elapsedRealtime() - started))
                    }
                }
                "display.show_animation" -> {
                    screen.hidePictures()
                    link.commandResult(requestId, true, org.json.JSONObject().put("restored", true))
                }
                "device.health" -> {
                    val battery = registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                    val level = battery?.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1) ?: -1
                    val scale = battery?.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1) ?: -1
                    val millivolts = battery?.getIntExtra(android.os.BatteryManager.EXTRA_VOLTAGE, -1) ?: -1
                    val status = battery?.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1) ?: -1
                    val plugged = battery?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, -1) ?: -1
                    val nothing = org.json.JSONObject.NULL
                    // The field names the SDK's gadgets use (esp32 noise_control.cpp, device.health).
                    link.commandResult(requestId, true, org.json.JSONObject().put("metrics", org.json.JSONObject()
                        .put("battery_pct", if (level >= 0 && scale > 0) level * 100 / scale else nothing)
                        .put("battery_mv", if (millivolts > 0) millivolts else nothing)
                        .put("charging", if (status >= 0) status == android.os.BatteryManager.BATTERY_STATUS_CHARGING || status == android.os.BatteryManager.BATTERY_STATUS_FULL else nothing)
                        .put("usb_power", if (plugged >= 0) plugged != 0 else nothing))
                        .put("version", BuildConfig.VERSION_NAME))
                }
                "camera.capture" -> {
                    // The owner sees every photo Muse takes: the camera opens on screen, and never while the device is locked.
                    when {
                        getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked ->
                            link.commandResult(requestId, false, error = "device_locked: the owner has to unlock the device first")
                        checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED ->
                            link.commandResult(requestId, false, error = "camera_capture_failed: the app has no camera permission")
                        MuseCapture.waiting?.isActive == true || recording ->
                            link.commandResult(requestId, false, error = "busy: the device is in use, try again shortly")
                        else -> {
                            val wait = kotlinx.coroutines.CompletableDeferred<ByteArray?>()
                            MuseCapture.waiting = wait
                            wakeScreen(); stayAwake(); leftForCamera = true
                            startActivity(Intent(this, CameraActivity::class.java).putExtra("muse_capture", true))
                            scope.launch {
                                val jpeg = kotlinx.coroutines.withTimeoutOrNull(25_000) { wait.await() }
                                MuseCapture.waiting = null
                                if (jpeg == null) link.commandResult(requestId, false, error = "camera_capture_failed: no photo was taken")
                                else link.commandResult(requestId, true, org.json.JSONObject().put("format", "jpeg-base64")
                                    .put("data_base64", android.util.Base64.encodeToString(jpeg, android.util.Base64.NO_WRAP)).put("bytes", jpeg.size))
                            }
                        }
                    }
                }
                "clock.set_timer" -> {
                    val seconds = params.optLong("seconds", 0)
                    require(seconds in 1..86400) { "seconds must be 1 to 86400" }
                    val entry = LocalClock.add(this, ClockCommand("timer", seconds = seconds, title = label))
                    link.commandResult(requestId, true, org.json.JSONObject().put("rings_at_ms", entry.due).put("seconds", seconds))
                    screen.flashPill(if (seconds < 120) "Timer: $seconds s" else "Timer: ${seconds / 60} min", 5000)
                }
                "clock.set_alarm" -> {
                    val hour = params.optInt("hour", -1); val minute = params.optInt("minute", -1)
                    require(hour in 0..23 && minute in 0..59) { "hour must be 0 to 23 and minute 0 to 59" }
                    val entry = LocalClock.add(this, ClockCommand("alarm", hour = hour, minute = minute, title = label))
                    link.commandResult(requestId, true, org.json.JSONObject().put("rings_at_ms", entry.due))
                    screen.flashPill("Alarm: %d:%02d".format(hour, minute), 5000)
                }
                "clock.cancel_all" -> {
                    val all = LocalClock.entries(this); all.forEach { LocalClock.change(this, it.id, "delete") }
                    link.commandResult(requestId, true, org.json.JSONObject().put("removed", all.size))
                }
                else -> {
                    dev.cameronpak.muser1.transport.Unhandled.command(command)
                    link.commandResult(requestId, false, error = "unknown command")
                }
            }
        } catch (error: Exception) { link.commandResult(requestId, false, error = "invalid_params: " + (error.message ?: "could not set it")) }
        watchClock()
    }
    private var clockWatch: Job? = null
    private var ringCard: AlarmCard? = null
    /** While something rings and this screen is in front, show the ringing card over it. */
    private fun watchClock() {
        return // the alarm list, which opens by itself when something rings, now carries the ringing card
        @Suppress("UNREACHABLE_CODE")
        if (clockWatch?.isActive == true) return
        clockWatch = scope.launch {
            while (true) {
                val list = LocalClock.entries(this@MainActivity)
                val ring = list.firstOrNull { it.state == "ringing" }
                if (ring != null && ringCard == null && foreground === this@MainActivity) {
                    wakeScreen(); stayAwake()
                    val card = AlarmCard(this@MainActivity,
                        { LocalClock.entries(this@MainActivity).filter { it.state == "ringing" }.forEach { LocalClock.change(this@MainActivity, it.id, "stop") } },
                        { LocalClock.entries(this@MainActivity).filter { it.state == "ringing" }.forEach { LocalClock.change(this@MainActivity, it.id, "snooze") } })
                    card.title = ring.title.ifBlank { if (ring.kind == "timer") "Timer" else "Alarm" }
                    card.time = java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
                    ringCard = card; screen.setLocked(false); screen.showOverlay(card)
                }
                if (ring == null && ringCard != null) { if (ringCard?.parent != null) screen.hideOverlay(); ringCard = null }
                if (ring == null && list.none { it.state == "active" || it.state == "paused" }) break
                delay(500)
            }
        }
    }
    // Local addition: the Spaces this r1 knows of, newest first, kept as slug and name.
    private fun knownSpaces(): List<Pair<String, String>> =
        SpaceList.parse(getSharedPreferences("spaces", MODE_PRIVATE).getString("list", null))
    private fun rememberSpaces(found: List<Pair<String, String>>, front: Boolean, restoreHidden: Boolean = false): Boolean {
        val prefs = getSharedPreferences("spaces", MODE_PRIVATE)
        val before = knownSpaces()
        val hidden = prefs.getStringSet("hidden", emptySet()).orEmpty()
        // Recent chat preserves removals. A search or explicit open can add a Space back.
        val merged = SpaceList.merge(before, hidden, found, front, restoreHidden)
        if (!merged.changed) return false
        prefs.edit().apply {
            if (merged.hidden != hidden) putStringSet("hidden", merged.hidden)
            if (merged.list != before) putString("list", SpaceList.encode(merged.list))
        }.apply()
        return merged.list != before
    }
    /** Take a Space off this r1's list and drop its kept copy. The Space itself stays with Muse. */
    private fun forgetSpace(slug: String) {
        val prefs = getSharedPreferences("spaces", MODE_PRIVATE)
        prefs.edit().putStringSet("hidden", prefs.getStringSet("hidden", emptySet()).orEmpty() + slug)
            .putString("list", SpaceList.encode(knownSpaces().filter { it.first != slug })).apply()
        SpaceFiles.forget(this, slug)
    }
    private class PendingSpaceLookup(val id: String, val link: MuseConnection) {
        val results = CompletableDeferred<List<Pair<String, String>>?>()
    }

    private var spaceLookup: PendingSpaceLookup? = null
    private var spaceLookupStatus: String? = null
    private var spacesPanel: SettingsPanel? = null
    private var spaceOpenJob: Job? = null

    private fun receiveSpaceLookup(link: MuseConnection, requestId: String, params: org.json.JSONObject) {
        val lookup = spaceLookup
        if (lookup == null || lookup.link !== link || lookup.id != params.opt("lookup_id") || lookup.results.isCompleted) {
            link.commandResult(requestId, false, error = "stale_lookup: there is no matching Space search on this device")
            return
        }
        val results = SpaceLookup.parseResults(params)
        if (results == null) {
            link.commandResult(requestId, false, error = "invalid_params: spaces must be an array of up to ${SpaceLookup.MAX_RESULTS} valid results")
            return
        }
        lookup.results.complete(results)
        link.commandResult(requestId, true)
    }

    private fun findSpacesWithMuse(link: MuseConnection, query: String) {
        val lookup = PendingSpaceLookup(java.util.UUID.randomUUID().toString(), link)
        spaceLookup = lookup
        spaceLookupStatus = "Finding Spaces…"
        spacesPanel?.rebuild()
        stopContinuous(false)
        sendTypedMessage(query.ifBlank { "Find my existing Spaces" }, plainConversation = true, outgoingMessage = SpaceLookup.queryPrompt(query, lookup.id)) { sent ->
            if (!sent) lookup.results.complete(null)
        }
        scope.launch {
            var status: String? = "No results from Muse. Try again."
            try {
                val found = withTimeoutOrNull(60_000) { lookup.results.await() }
                if (spaceLookup !== lookup || connection !== link || found == null) return@launch
                rememberSpaces(found, front = true, restoreHidden = true)
                if (found.isEmpty()) status = "No matching Spaces" else status = null
            } finally {
                if (spaceLookup === lookup) {
                    spaceLookup = null
                    spaceLookupStatus = status
                    spacesPanel?.rebuild()
                }
            }
        }
    }

    /** The Spaces list, opened from the tray. It also looks through recent chat for Spaces built elsewhere. */
    private fun showSpaces() {
        var removing = "" // the row held down: its next tap removes it
        var lastQuery = ""
        var openStatus: String? = null
        lateinit var panel: SettingsPanel
        fun openFromTray(slug: String, name: String? = null) {
            openSpace(slug, name, panel) { status ->
                openStatus = status
                if (spacesPanel === panel) panel.rebuild()
            }
        }
        panel = SettingsPanel(this, AvatarSync.accentBright(this), {
            val saved = knownSpaces()
            buildList {
                add(SettingsRow("", "Find older Spaces", kind = RowKind.ACTION) {
                    showSpaceSearch(lastQuery, onFind = { link, query ->
                        lastQuery = query
                        openStatus = null
                        findSpacesWithMuse(link, query)
                    }, onOpen = { slug -> lastQuery = slug; openFromTray(slug, slug) })
                })
                add(SettingsRow("", "Build for R1", kind = RowKind.ACTION) { showComposer(spaceBuild = true) })
                spaceLookupStatus?.let { add(SettingsRow("", it, kind = RowKind.STATUS) {}) }
                openStatus?.let { add(SettingsRow("", it, kind = RowKind.STATUS) {}) }
                for ((slug, name) in saved) {
                    add(SettingsRow("Saved Spaces · hold to remove", name, { if (removing == slug) "Remove?" else "Open" }, hold = { removing = slug }) {
                        if (removing == slug) forgetSpace(slug) else openFromTray(slug)
                        removing = ""
                    })
                }
                if (saved.isEmpty() && spaceLookupStatus == null) {
                    add(SettingsRow("", "No Spaces yet", kind = RowKind.STATUS) {})
                }
            }
        }, { screen.hideOverlay() }, "Spaces")
        screen.showOverlay(panel) {
            if (spacesPanel === panel) spacesPanel = null
        }
        spacesPanel = panel
        val link = connection ?: return
        scope.launch {
            val found = withContext(Dispatchers.IO) { runCatching { link.spaces(100) }.getOrDefault(emptyList()) }
            if (connection === link && rememberSpaces(found, front = false) && spacesPanel === panel) panel.rebuild()
        }
    }

    private fun showSpaceSearch(
        query: String,
        onFind: (MuseConnection, String) -> Unit,
        onOpen: (String) -> Unit,
    ) {
        if (composer != null) return
        val input = android.widget.EditText(this).apply {
            setSingleLine(true)
            hint = tr("Title or slug (optional)")
            filters = arrayOf(android.text.InputFilter.LengthFilter(120))
            setText(query)
            selectAll()
        }
        val dialog = MuseAlertDialogBuilder(this).setTitle(tr("Find older Spaces"))
            .setView(input)
            .setNegativeButton(tr("Cancel"), null)
            .setNeutralButton(tr("Open by slug"), null)
            .setPositiveButton(tr("Find with Muse"), null)
            .create()
        composer = dialog
        dialog.setOnDismissListener { composer = null }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val text = input.text.toString().trim()
                val link = connection
                when {
                    link == null || !connected -> input.error = tr("Connect to Muse to search")
                    recording || sending || !historyLoaded || spaceLookup != null -> input.error = tr("Wait for the current turn to finish.")
                    else -> {
                        dialog.dismiss()
                        onFind(link, text)
                    }
                }
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                val slug = input.text.toString().trim()
                if (!SpaceFiles.slug.matches(slug)) {
                    input.error = tr("Enter the Space slug, using lowercase letters, numbers, or hyphens")
                } else {
                    dialog.dismiss()
                    onOpen(slug)
                }
            }
            input.requestFocus()
            dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        }
        dialog.show()
    }

    /** Fetch a Space's entry page from the workspace, then run the Space in the page viewer. */
    private fun openSpace(
        slug: String,
        name: String? = null,
        panel: SettingsPanel? = null,
        onStatus: (String?) -> Unit = { status -> if (status != null) screen.flashPill(status, 4000) },
    ) {
        if (!SpaceFiles.slug.matches(slug)) return
        spaceOpenJob?.cancel()
        onStatus(tr("Opening…"))
        spaceOpenJob = scope.launch {
            val ready = withContext(Dispatchers.IO) { SpaceFiles.prepare(this@MainActivity, slug) }
            if (foreground !== this@MainActivity || (panel != null && spacesPanel !== panel)) return@launch
            if (!ready) {
                onStatus(tr("Could not load the Space"))
                return@launch
            }
            if (name != null) {
                val title = if (name == slug) knownSpaces().firstOrNull { it.first == slug }?.second ?: name else name
                rememberSpaces(listOf(slug to title), front = true, restoreHidden = true)
            }
            onStatus(null)
            leftForCamera = true
            startActivity(Intent(this@MainActivity, WebActivity::class.java).putExtra("space", slug))
        }
    }
    private fun openLink(url: String) {
        if (url.startsWith("r1space:")) { openSpace(url.removePrefix("r1space:")); return }
        if (!url.startsWith("http")) return
        leftForCamera = true // keep the Muse link while the page is open
        startActivity(Intent(this, WebActivity::class.java).putExtra("url", url))
    }

    // Pictures from the Muse's machine are kept in files/media and referenced from the history by a
    // marker. The conversation page draws them as a grid.
    private val mediaDir get() = java.io.File(filesDir, "media").apply { mkdirs() }
    /**
     * A picture from a public https address Muse sent, saved in the media folder; null if it cannot be had.
     * Addresses on this device or the home network are refused, at the first address and at each redirect.
     */
    private fun fetchPublicImage(address: String): java.io.File? = runCatching {
        val file = java.io.File(mediaDir, mediaName(address))
        if (file.length() > 0) return@runCatching file
        var next = address
        repeat(4) {
            val url = java.net.URL(next)
            if (url.protocol != "https" || url.userInfo != null) return@runCatching null
            val local = java.net.InetAddress.getAllByName(url.host).any { a ->
                a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress || a.isAnyLocalAddress || a.isMulticastAddress ||
                    (a is java.net.Inet6Address && (a.address[0].toInt() and 0xfe) == 0xfc) ||                         // fc00::/7
                    (a is java.net.Inet4Address && (a.address[0].toInt() and 0xff) == 100 && (a.address[1].toInt() and 0xc0) == 64)  // 100.64/10
            }
            if (local) return@runCatching null
            val open = (url.openConnection() as javax.net.ssl.HttpsURLConnection).apply { connectTimeout = 8000; readTimeout = 12000; instanceFollowRedirects = false }
            try {
                when (open.responseCode) {
                    200 -> {
                        val bytes = open.inputStream.use { it.readNBytes(6 * 1024 * 1024) }
                        if (bytes.size <= 200) return@runCatching null
                        val size = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
                        if (size.outWidth <= 0) return@runCatching null                    // not a picture
                        file.writeBytes(bytes); return@runCatching file
                    }
                    301, 302, 303, 307, 308 -> next = java.net.URL(url, open.getHeaderField("Location") ?: return@runCatching null).toString()
                    else -> return@runCatching null
                }
            } finally { open.disconnect() }
        }
        null
    }.getOrNull()
    private val unhandled get() = getSharedPreferences("muse_unhandled", MODE_PRIVATE)
    private fun mediaName(path: String) = java.security.MessageDigest.getInstance("SHA-256").digest(path.trimStart('/').toByteArray()).joinToString("") { "%02x".format(it) }.take(24) + ".img"
    private val picturesShown = mutableSetOf<String>()
    /** Muse also writes a picture into its text, as Markdown with a sandbox: address. Take those out and show them. */
    private val inlinePicture = Regex("""!\[[^\]]*]\(sandbox:/*([^)\s]+)\)""")
    private fun takeInlinePictures(text: String): String {
        val paths = inlinePicture.findAll(text).map { it.groupValues[1] }.toList()
        if (paths.isEmpty()) return text
        receiveImages("inline-" + mediaName(paths.joinToString()), paths, fresh = true)
        return text.replace(inlinePicture, "").replace(Regex("\n{3,}"), "\n\n").trim()
    }
    private suspend fun fetchPictures(link: MuseConnection, paths: List<String>): List<java.io.File> = withContext(Dispatchers.IO) {
        mediaDir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(80)?.forEach { it.delete() }
        paths.take(6).mapNotNull { path -> runCatching {
            val file = java.io.File(mediaDir, mediaName(path))
            if (file.length() == 0L) file.writeBytes(link.file(path) ?: return@runCatching null)
            file
        }.getOrNull() }
    }
    private fun keepPictures(key: String, files: List<java.io.File>) {
        val turn = activeTurn?.takeIf { sending } ?: ConversationTurn().also { history.add(it) }
        turn.replies[key] = "[[r1_images:" + files.joinToString("|") { it.name } + "]]"
        historyStore.save(history); renderConversation()
    }
    /** Pictures Muse put in the chat, such as four avatar options. */
    private fun receiveImages(id: String, paths: List<String>, fresh: Boolean = false) {
        val seen = getSharedPreferences("outside_messages", MODE_PRIVATE)
        val known = seen.getString("ids", "").orEmpty().split(',').filter { it.isNotBlank() }
        if ("img-$id" in known) return
        seen.edit().putString("ids", (known + "img-$id").takeLast(60).joinToString(",")).apply()
        if (!fresh && android.os.SystemClock.elapsedRealtime() - connectedAt < 4000) return // backlog, not news
        // The same picture often comes twice: as its own event and inside the message's text.
        val names = paths.map { mediaName(it) }
        if (names.all { it in picturesShown || history.takeLast(4).any { turn -> turn.replies.values.any { reply -> it in reply } } }) return
        picturesShown.addAll(names); if (picturesShown.size > 200) picturesShown.clear()
        val link = connection ?: return
        scope.launch {
            val files = fetchPictures(link, paths)
            if (files.isEmpty()) { screen.flashPill("Muse sent pictures, but they could not be loaded"); return@launch }
            val dark = asleepLink
            wakeScreen(); stayAwake()
            keepPictures("images-$id", files)
            screen.postDelayed({ screen.showPictures(files, 20_000) }, if (dark) 1500L else 0L)
        }
    }
    /** display.show_image: Muse asks this gadget to show one picture. */
    private fun showMuseImage(link: MuseConnection, requestId: String, path: String, durationMs: Long) {
        scope.launch {
            val started = android.os.SystemClock.elapsedRealtime()
            val files = fetchPictures(link, listOf(path))
            if (files.isEmpty()) { link.commandResult(requestId, false, error = "download_failed: the device could not read $path from this VM"); return@launch }
            val dark = asleepLink
            wakeScreen(); stayAwake()
            keepPictures("images-$requestId", files)
            screen.postDelayed({ screen.showPictures(files, durationMs) }, if (dark) 1500L else 0L)
            link.commandResult(requestId, true, org.json.JSONObject().put("shown_for_ms", durationMs).put("bytes", files[0].length())
                .put("download_ms", android.os.SystemClock.elapsedRealtime() - started))
        }
    }

    /**
     * A note recorded on the voice-notes screen is kept on the device first, then sent as an ordinary
     * voice turn. If Muse is not connected or a turn is under way, it waits and goes out later.
     */
    private val notesDir get() = java.io.File(filesDir, "notes").apply { mkdirs() }
    private var noteRetry: Job? = null
    private fun queuedNoteFiles() = notesDir.listFiles()?.filter { it.name.endsWith(".wav") }?.sortedBy { it.name }.orEmpty()
    private fun refreshQueuedNotes() { if (::screen.isInitialized) screen.queuedNotesCount = queuedNoteFiles().size }
    private fun discardQueuedNotes() {
        noteRetry?.cancel(); noteRetry = null
        val count = queuedNoteFiles().count { it.delete() }
        refreshQueuedNotes()
        if (count > 0 && ::screen.isInitialized) screen.flashPill("Cleared $count queued note${if (count == 1) "" else "s"}", 3000)
    }
    private fun sendVoiceNote(wav: ByteArray) {
        val file = java.io.File(notesDir, "note-" + System.currentTimeMillis() + ".wav")
        try { file.writeBytes(wav) } catch (_: Exception) { screen.flashPill("The voice note could not be saved"); return }
        refreshQueuedNotes()
        if (connection == null || !connected) screen.flashPill("Note saved. Sending when connected", 6000)
        else if (recording || sending) screen.flashPill("Note saved. Sending next", 5000)
        sendWaitingNotes()
    }
    private fun sendWaitingNotes() {
        val file = queuedNoteFiles().firstOrNull() ?: run { refreshQueuedNotes(); return }
        val current = connection
        if (current == null || !connected) return                     // tried again when the link is back
        if (recording || sending) {
            noteRetry?.cancel(); noteRetry = scope.launch { delay(15_000); sendWaitingNotes() }
            return
        }
        val wav = try { file.readBytes() } catch (_: Exception) { file.delete(); refreshQueuedNotes(); return }
        android.util.Log.i("MuseR1", "note: sending " + wav.size + " bytes, " + (queuedNoteFiles().size - 1) + " more waiting")
        stayAwake()
        startVoiceTurn()
        val thisTurn = turn
        sendJob = scope.launch {
            try {
                startReplyWaiting()
                val userId = withContext(Dispatchers.IO) { current.sendVoice(wav, "This is a voice note I recorded on my Rabbit r1. Keep what matters from it and reply briefly.") }
                file.delete()
                refreshQueuedNotes()
                android.util.Log.i("MuseR1", "note: sent")
                if (queuedNoteFiles().isNotEmpty()) { noteRetry?.cancel(); noteRetry = scope.launch { delay(15_000); sendWaitingNotes() } }
                if (connection === current && turn == thisTurn && transcriptPending) fetchTranscript(current, userId, thisTurn)
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                android.util.Log.i("MuseR1", "note: send failed " + error.javaClass.simpleName)
                if (connection === current && turn == thisTurn) {
                    sending = false; replySpeechStopped = true; speech.stop(); transcriptPending = false; turnTimeout?.cancel()
                    releaseScreenAwake(); updateStatus("SEND FAILED"); refreshQueuedNotes(); screen.flashPill("Note kept. It will be sent later", 6000)
                }
            }
        }
        turnTimeout?.cancel()
        turnTimeout = scope.launch { delay(300_000); if (sending) timeoutTurn() }
    }

    private fun receiveReply(id: String, text: String, done: Boolean) {
        if (briefingRequestActive) {
            if (done && text.isNotEmpty()) { briefingReplyBuffer.clear(); briefingReplyBuffer.append(text) }
            else briefingReplyBuffer.append(text)
            if (done) {
                val reply = briefingReplyBuffer.toString()
                // Muse often answers in two messages: a holding reply ("give me a second"), then the
                // real answer. Only text that looks like a briefing ends the wait; anything else
                // stays pending for the next message, up to the refresh timeout.
                if (!briefingCommandReceived && BriefingParser.isCommandTalk(reply)) {
                    // Muse explained a problem with the command instead of writing the briefing.
                    endBriefingRequest("Muse sent a note instead of a briefing. Pull down or tap to retry.")
                    return
                }
                if (!briefingCommandReceived && !BriefingParser.isBriefingCandidate(reply)) {
                    briefingReplyBuffer.clear()
                    return
                }
                val fallback = if (!briefingCommandReceived) BriefingParser.fromPlainText(reply) else null
                if (fallback != null) {
                    latestBriefing = fallback
                    scope.launch { runCatching { briefingStore.save(fallback) } }
                    screen.setBriefing(fallback, loading = false, error = null)
                } else if (!briefingCommandReceived) {
                    screen.setBriefing(latestBriefing, loading = false, error = "Muse didn't return a briefing. Pull down or tap to retry.")
                } else {
                    screen.setBriefing(latestBriefing, loading = false, error = null)
                }
                endBriefingRequest()
            }
            return
        }
        wakeScreen()
        stayAwake()
        val current = activeTurn ?: return
        current.replies[id] = if (done && text.isNotEmpty()) text else current.replies.getOrDefault(id, "") + text
        if (done) current.replies[id] = takeInlinePictures(current.replies.getValue(id))
        historyStore.save(history)
        renderConversation()
        val fullReply = current.replies.getValue(id)
        if (fullReply.isNotBlank() && !replyStarted) {
            replyStarted = true; clearReplyWaiting()
            updateStatus(funText("답변 받는 중", "応答を受信中", "Receiving reply"))
        }
        run {
            val stream = replyStreams.getOrPut(id) { ReplySpeechStream() }
            val parts = stream.update(fullReply, done)
            if (!quietMode && !replySpeechStopped && !museVoice) parts.forEach { part ->
                speech.enqueue(part.text, part.offset, { stream.text }, replyLanguage())
            }
            // Speak the finished reply in Muse's own voice. Android's voice is the fallback.
            if (done && museVoice && !quietMode && !replySpeechStopped && fullReply.isNotBlank() && museVoiceSpoken.add(id)) {
                speakInMuseVoice(id, fullReply)
            }
        }
        if (done) {
            sending = false; turnTimeout?.cancel(); connection?.finishTurn(); updateStatus("REPLY RECEIVED")
            if (simpleMode && fullReply.length > LONG_ANSWER) screen.post { screen.openAnswer() }
            if (current.replies.getValue(id).isBlank() && continuous) { stopContinuous(); return }
            if (quietMode || replySpeechStopped || !speech.hasPlayback) {
                releaseScreenAwake()
                if (continuous) scheduleListening()
            }
        }
    }

    private var clockPanel:ClockPanel?=null
    private var clockDialog:android.app.Dialog?=null
    internal fun showClockPanel(command:ClockCommand?=null){
        closeDeskClock()
        if(recording)finishRecording(false)
        if(clockDialog!=null){command?.let{clockPanel?.command(it)};return}
        speech.stop()
        val d=MuseDialog(this,R.style.Theme_Muse)
        val panel=ClockPanel(this){d.dismiss()}
        clockPanel=panel;clockDialog=d;d.setContentView(panel.view)
        d.setOnDismissListener{panel.pause();clockPanel=null;clockDialog=null;refreshClockStatus()}
        d.setOnKeyListener{_,code,ev->if(code==KeyEvent.KEYCODE_DPAD_UP||code==KeyEvent.KEYCODE_DPAD_DOWN){if(ev.action==KeyEvent.ACTION_DOWN)panel.scrollBy(if(code==KeyEvent.KEYCODE_DPAD_UP)-1 else 1);true}else false}
        d.show()
        d.window?.apply{
            setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT,android.view.ViewGroup.LayoutParams.MATCH_PARENT)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            decorView.systemUiVisibility=View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        }
        panel.resume();command?.let{panel.command(it)}
    }

    private fun handleLocalClock(text:String,voice:Boolean):Boolean {
        val interpreting=if(voice)activeLanguageMode.interpreting else languageMode.interpreting
        val command=ReminderCommand.parse(text,interpreting) ?: LocalClockCommand.parse(text,interpreting) ?: return false
        sending=false;transcriptPending=false;turnTimeout?.cancel()
        releaseScreenAwake()
        val notice=UiText.text(this,"R1 알람·타이머 화면에서 확인해 주세요. 아직 설정을 확정하지 않았습니다.","R1のアラーム画面で確認してください。まだ確定していません。","Confirm on the R1 clock screen. Not scheduled yet.")
        if(!voice)activeTurn=ConversationTurn().also{it.user=text;history.add(it)}
        activeTurn?.replies?.set("local-clock",notice);historyStore.save(history);renderConversation();updateStatus("READY")
        showClockPanel(command)
        return true
    }

    private fun receiveTranscript(text: String) {
        val current = activeTurn ?: return
        current.user = text
        transcriptPending = false
        transcriptFetch?.cancel()
        historyStore.save(history)
        renderConversation()
    }

    override fun onResume() {
        super.onResume()
        foreground = this
        if (gadgetApps.isRunning) gadgetApps.onScreenChanged(true)
        if (::screen.isInitialized) { lockJob?.cancel(); screen.setLocked(false); screen.music.start(); watchClock(); refreshQueuedNotes()
            bluetoothPage?.takeIf { it.view.isAttachedToWindow }?.start() }
        if (::screen.isInitialized && wokeFromStop) { wokeFromStop = false; screen.postDelayed({ screen.wake() }, 400) }
        stayAwake()
        NetworkStatusView.viaPhone = { connected && connection?.viaTunnel == true }
        ControlTray.linkKind = { if (connected && connection?.viaTunnel == true) 2 else if (ownNetwork()) 1 else if (gadgetReady) 2 else 0 }
        if (BuildConfig.DEMO) { networkStatus.showDemo(); showOfflineDemo(); return }
        resumePhoneLink()
        networkStatus.start()
        if(!networkWatching) {
            networkWatching=true
            getSystemService(android.net.ConnectivityManager::class.java).registerDefaultNetworkCallback(connectionNetworkCallback)
        }
        lastInteraction=android.os.SystemClock.elapsedRealtime()
        if(returnToSettings) { returnToSettings=false;showSettingsMenu() }
        settingsDialog?.refreshStatus()
        if(!batteryRegistered){registerReceiver(batteryReceiver,android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED));batteryRegistered=true}
        if (keepScreenAwake) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        quickButton.removeCallbacks(playbackControls);quickButton.post(playbackControls)
        clockStatus.removeCallbacks(clockStatusTicker);clockStatus.post(clockStatusTicker)
        clockPanel?.resume()
        loadHistory()
        shake.reset()
        sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sensors.registerListener(shakeListener, it, SensorManager.SENSOR_DELAY_UI)
        }
        try {
            // A token that has just arrived opens pairing by itself, so the owner goes straight to the phone.
            val freshToken = java.io.File(filesDir, "pending-sdk-token").exists()
            store.importPendingToken()
            if (freshToken && store.sdkToken() != null && store.credentials() == null) pairWhenSeen = true
            if (freshToken && store.credentials() != null && !pairingRefused) freshTokenWaiting = true
            store.importPendingElevenLabs()
            if (store.credentials() == null) {
                updateStatus("NOT PAIRED")
                if (hasConversation) renderConversation()
                else screen.showNotice(if (store.sdkToken() == null) "SDK token needed.\nThen pair with Muse on your phone."
                    else "Hold the empty background, choose Pair with Muse, then add a gadget on your phone.")
                if (pairWhenSeen || pairingRequested && getSystemService(android.bluetooth.BluetoothManager::class.java).adapter.isEnabled) startPairing()
            } else if (freshToken && pairingRefused) { freshTokenWaiting = false; disconnect(); repairPairingRequested = true; startPairing() }
            else if(pairingRequested && repairPairingRequested) startPairing()
            else if (connection == null && !repairPairingRequested) connect()
        } catch (_: Exception) { updateStatus("SECURE STORAGE ERROR"); screen.showNotice("Couldn't open the device credentials.") }
        cancelBeat()
        if (asleepLink) { asleepLink = false; sleepLock?.takeIf { it.isHeld }?.release() }
        if (leftForCamera || cameraFromService) {
            leftForCamera = false; cameraFromService = false
            // Still connected: a photo taken in the camera can go straight out.
            if (connected) screen.postDelayed({ sendPendingPhoto() }, 350)
        }
        pendingShortcut?.let { shortcut -> pendingShortcut = null; screen.post { runShortcut(shortcut) } }
        offerPendingShare()
    }

    private var demoShown = false
    private fun showOfflineDemo() {
        if (demoShown) return
        demoShown = true
        val scene = intent.getStringExtra("demo_scene") ?: "chat"
        history.clear()
        batteryPercent=86; charging=true; refreshBatteryStatus()
        getSharedPreferences("local_clock", MODE_PRIVATE).edit().remove("entries").commit()
        if(scene=="alarms" || scene=="home") {
            val due=System.currentTimeMillis()+3600000
            val fixtures=org.json.JSONArray().put(org.json.JSONObject().put("id","demo-reminder").put("kind","alarm").put("due",due).put("title","Weekend walk").put("hour",9).put("minute",0))
            getSharedPreferences("local_clock", MODE_PRIVATE).edit().putString("entries",fixtures.toString()).commit()
        }
        refreshClockStatus()
        val user = UiText.text(this, "산책 준비물을 알려줘.", "散歩の持ち物を教えて。", "What should I bring for a walk?")
        val answer = UiText.text(this, "물과 편한 신발을 챙기세요. 날씨도 확인해요.", "水と歩きやすい靴を。天気も確認しましょう。", "Bring water and comfortable shoes. Check the weather before leaving.")
        val turn = when (scene) {
            "translate" -> ConversationTurn("가까운 카페가 어디인가요?", linkedMapOf("demo" to "近くのカフェはどこですか？"), "일본어")
            "photo" -> ConversationTurn(UiText.text(this,"[사진] 이 안내문을 번역해 줘.","[写真] この案内を翻訳して。","[Photo] Translate this sign."), linkedMapOf("demo" to UiText.text(this,"OPEN 9:00–18:00\n영업시간: 오전 9시~오후 6시","OPEN 9:00–18:00\n営業時間：午前9時〜午後6時","OPEN 9:00–18:00\nOpening hours: 9 AM to 6 PM")))
            else -> ConversationTurn(user, linkedMapOf("demo" to answer))
        }
        history.add(turn); historyLoaded = true
        languageMode = LanguageMode(scene == "translate", InputLanguage.KOREAN, InputLanguage.JAPANESE)
        voiceMode = if (scene != "avatar-speaking") 2 else 0; refreshLanguageControls(); refreshQuickControls(); renderConversation()
        status.text = "OFFLINE DEMO · SAMPLE DATA"
        scope.launch {
            historyStore.save(history)
            val memo = UiText.text(this@MainActivity,"물 사기\n산책 경로 확인\n카메라 충전","水を買う\n散歩コースを確認\nカメラを充電","Buy water\nCheck the walking route\nCharge the camera")
            LibraryStore(this@MainActivity).save(listOf(
                SavedItem("demo-favorite","favorite",user,answer,0),
                SavedItem("demo-memo","memo",UiText.text(this@MainActivity,"주말 준비","週末の準備","Weekend plan"),memo,0),
                SavedItem("demo-todo","todo",UiText.text(this@MainActivity,"주말 할 일","週末のタスク","Weekend checklist"),memo,0,memo.lines().mapIndexed { i,t -> TaskItem(t,i==0) })
            ))
            delay(300)
            when (scene) {
                "avatar-speaking" -> screen.setState("MUSE IS SPEAKING")
                "avatar-charging" -> { screen.setState("READY");screen.setCharging(true) }
                "clock" -> { deskClock=DeskClockDialog(this@MainActivity,{86}) { deskClock=null };deskClock?.show() }
                "alarms" -> showClockPanel()
                "reminder" -> showClockPanel(ClockCommand("reminder",title="Weekend walk"))
                "settings" -> showSettingsMenu()
                "reading" -> showReadingSettings()
                "quick" -> showQuickQuestions()
                "languages" -> showDisplayLanguages()
                "keyboard" -> showComposer(UiText.text(this@MainActivity,"일본어로 인사하는 법을 알려줘.","韓国語の挨拶を教えて。","How do I say hello in Korean?"))
                "tasks", "favorites" -> startActivity(Intent(this@MainActivity,LibraryActivity::class.java).putExtra("mode",if(scene=="tasks")2 else 1))
            }
        }
    }

    // setup check (SetupDoctor) and side-button tap options

    private fun doctorSummary(): String {
        val failed = doctorFindings().count { it.verdict == false }
        return if (failed == 0) "OK" else "$failed issue${if (failed == 1) "" else "s"}"
    }

    private fun doctorFindings() = listOf(
        SetupDoctorLogic.home(SetupDoctor.isHomeHolder(this), SetupDoctor.otherLaunchers(this)),
        SetupDoctorLogic.keymap(doctorKeymapTested, SideButtonService.lastPairingKeyAt > 0L),
        SetupDoctorLogic.rabbit(SetupDoctor.installedRabbit(this)),
        SetupDoctorLogic.network(SetupDoctor.online(this)))

    private fun showSetupDoctor() {
        val findings = doctorFindings()
        controls?.dismiss()
        controls = MuseAlertDialogBuilder(this).setTitle(tr("Setup check"))
            .setItems(findings.map { (when (it.verdict) { true -> "✓ "; false -> "✗ "; null -> "· " }) + it.title }.toTypedArray()) { _, which ->
                showFinding(findings[which])
            }
            .setPositiveButton("Close", null).show()
    }

    private fun showFinding(finding: SetupDoctorLogic.Finding) {
        val dialog = MuseAlertDialogBuilder(this).setTitle(finding.title).setMessage(finding.detail)
        when (finding.action) {
            SetupDoctorLogic.ACTION_FIX_HOME -> dialog.setPositiveButton(tr("Make default home")) { _, _ -> requestHomeRole() }
            SetupDoctorLogic.ACTION_TEST_KEYMAP -> dialog.setPositiveButton(tr("Test")) { _, _ -> runKeymapTest() }
            SetupDoctorLogic.ACTION_OPEN_NETWORK -> dialog.setPositiveButton(tr("Open settings")) { _, _ ->
                leftForCamera = true; startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }
        }
        controls?.dismiss()
        controls = dialog.setNegativeButton("Close", null).show()
    }

    private fun runKeymapTest() {
        val before = SideButtonService.lastPairingKeyAt
        doctorKeymapTested = true
        screen.showHome()
        screen.showNotice("Hold the side button for 2 seconds…")
        scope.launch {
            delay(6000)
            if (recording || sending || foreground !== this@MainActivity) return@launch // never clobber a live turn
            val seen = SideButtonService.lastPairingKeyAt != before
            updateStatus(if (seen) "SIDE BUTTON OK" else "NO PRESS SEEN")
        }
    }

    /** Current Android Assistant app. This ROM grants the role from a computer. */
    private fun assistantLabel():String {
        val pkg=Settings.Secure.getString(contentResolver,"assistant")?.substringBefore('/').orEmpty()
        return if(pkg.isBlank())"None" else runCatching{packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg,0)).toString()}.getOrDefault(pkg)
    }

    /** Text shared from another app lands in the composer, ready to send. */
    private fun takeShare(from:Intent?) {
        if(from?.action!=Intent.ACTION_SEND)return
        val text=from.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        from.action=null
        if(text.isEmpty())return
        pendingShare=text.take(4000)
        wakeScreen()
        if(foreground===this)offerPendingShare()
    }
    /** Opens the composer for a share that arrived while the screen was off or the app was behind. */
    private fun offerPendingShare() {
        val text=pendingShare?:return
        if(foreground!==this || !historyLoaded)return
        pendingShare=null
        if(composer!=null||recording||sending){screen.showNotice(UiText.text(this,"지금 작업이 끝난 뒤 다시 공유해 주세요.","今の処理が終わってから共有してください。","Share again when the current turn ends."));return}
        showComposer(text,true)
    }

    private fun requestHomeRole() {
        val manager = getSystemService(RoleManager::class.java)
        if (manager?.isRoleAvailable(RoleManager.ROLE_HOME) == true) {
            startActivityForResult(manager.createRequestRoleIntent(RoleManager.ROLE_HOME), 4071)
        } else { leftForCamera = true; startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        // Re-read every check once the system home-role dialog has had its say.
        if (requestCode == 4071) showSetupDoctor()
    }

    private fun sideTapLabel() = when (getSharedPreferences("gadget_ui", MODE_PRIVATE).getString("side_button_tap", "lock")) {
        "back" -> "Go back"; "camera" -> "Camera"; else -> "Rest or lock"
    }

    private fun cycleSideTap() {
        val order = listOf("lock", "back", "camera")
        val prefs = getSharedPreferences("gadget_ui", MODE_PRIVATE)
        prefs.edit().putString("side_button_tap", order[(order.indexOf(prefs.getString("side_button_tap", "lock")) + 1).mod(order.size)]).apply()
    }

    private fun sideDoubleTapLabel() = when (getSharedPreferences("gadget_ui", MODE_PRIVATE).getString("side_button_double_tap", "call")) {
        "call" -> "Muse call"; "camera" -> "Camera"; "quiet" -> "Mute / unmute"; "notes" -> "Voice notes"; "tray" -> "Control tray"; else -> "Off"
    }

    private fun cycleSideDoubleTap() {
        val order = listOf("call", "camera", "quiet", "notes", "tray", "none")
        val prefs = getSharedPreferences("gadget_ui", MODE_PRIVATE)
        prefs.edit().putString("side_button_double_tap", order[(order.indexOf(prefs.getString("side_button_double_tap", "call")) + 1).mod(order.size)]).apply()
    }

    internal fun toggleMuteFromService() {
        toggleReplyMute()
        if (::screen.isInitialized) screen.flashPill(when (voiceMode) { 1 -> "Unprompted replies muted"; 2 -> "Silent mode on"; else -> "All replies spoken" }, 3500)
    }

    internal fun runShortcut(shortcut: String) {
        if (!::screen.isInitialized || !simpleMode) return
        when (shortcut) {
            "notes" -> screen.openNotes()
            "tray" -> screen.openTray()
        }
    }

    // ---- Phone link: the r1 as a Bluetooth gadget, with the phone as its speaker, microphone and way to Muse ----
    private var phoneLink: PairingServer? = null
    private var gadgetAudio: dev.cameronpak.muser1.gadget.GadgetAudio? = null
    private var gadgetTicker: Job? = null
    private var gadgetTalking = false
    private var gadgetSpeaking = false
    /** True when a phone is connected over the gadget link and has proved it is the owner's. */
    private val gadgetReady get() = phoneLink?.gadget?.let { it.ready && it.proved } == true
    private val phoneLinkOn get() = getSharedPreferences("gadget_ui", MODE_PRIVATE).getBoolean("phone_link", false)
    private val staticBleAddress: Boolean by lazy {
        dev.cameronpak.muser1.pairing.PhoneLinkBondPolicy.isStaticPublicAddress()
    }
    private val androidRpaBonding: Boolean
        get() = getSharedPreferences("gadget_ui", MODE_PRIVATE).getBoolean("android_rpa_bonding", true)
    private fun androidRpaBondingLabel() = when {
        staticBleAddress -> "Not needed (static BLE address)"
        androidRpaBonding -> "On (for Android phones)"
        else -> "Off (for iPhone)"
    }
    private fun toggleAndroidRpaBonding() {
        val ui = getSharedPreferences("gadget_ui", MODE_PRIVATE)
        if (staticBleAddress) {
            MuseAlertDialogBuilder(this).setTitle("Static BLE address active")
                .setMessage("This R1 advertises a non-rotating public BLE address (${dev.cameronpak.muser1.pairing.PhoneLinkBondPolicy.LE_PRIVACY_PROP}=false), so iOS and Android reconnect without OS Bluetooth bonding.")
                .setPositiveButton("Close", null).show()
            return
        }
        if (androidRpaBonding) {
            ui.edit().putBoolean("android_rpa_bonding", false).apply()
            screen.refreshSettings()
            return
        }
        MuseAlertDialogBuilder(this).setTitle("Android RPA bonding")
            .setMessage("OS Bluetooth bonding lets unpatched Android phones follow rotating addresses, but breaks iOS reconnects. For iOS or bond-free Android, apply the static BLE address patch in docs/ble-public-address.md instead.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Turn on") { _, _ ->
                ui.edit().putBoolean("android_rpa_bonding", true).apply()
                screen.refreshSettings()
            }.show()
    }
    private fun phoneLinkLabel() = when {
        !phoneLinkOn -> "Off"
        gadgetReady -> "On. Phone connected"
        phoneLink == null -> "On. Not running"
        staticBleAddress -> "On. Waiting (static BLE address)"
        else -> "On. Waiting for your phone"
    }
    private fun ownNetwork(): Boolean = getSystemService(android.net.ConnectivityManager::class.java).let { cm ->
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true }
    /** Ask the phone for the tunnel exactly while it is needed: the phone is there and this r1 has no network. */
    private fun updateTunnel() { phoneLink?.gadget?.wantTunnel(gadgetReady && !ownNetwork()) }
    private val tunnelInbox = java.util.concurrent.Executors.newSingleThreadExecutor()
    /** Settings, Phone link: switch the link on or off. Switching on asks for Bluetooth first when it is missing. */
    private fun togglePhoneLink() {
        val ui = getSharedPreferences("gadget_ui", MODE_PRIVATE)
        if (phoneLinkOn) { ui.edit().putBoolean("phone_link", false).apply(); stopPhoneLink(); screen.refreshSettings(); return }
        if (store.sdkToken() == null) { screen.showNotice("Install your SDK token securely over USB first."); return }
        val needed = arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE)
            .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (needed.isNotEmpty()) { requestPermissions(needed.toTypedArray(), 3); return }
        if (!getSystemService(android.bluetooth.BluetoothManager::class.java).adapter.isEnabled) {
            screen.flashPill("Turn Bluetooth on first", 4000); startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)); return
        }
        ui.edit().putBoolean("phone_link", true).apply()
        startGadgetLink()
        screen.refreshSettings()
        if (phoneLink != null) {
            val bondHint = if (dev.cameronpak.muser1.pairing.PhoneLinkBondPolicy.shouldAutoBond(staticBleAddress, androidRpaBonding))
                ", and accept the Bluetooth pairing on both."
            else "."
            screen.showNotice("Phone link is on.\n\nIn Muse on your phone, add a gadget and choose ${store.identity.gadgetName}.\n\nThen confirm here$bondHint")
        }
    }
    private fun stopPhoneLink() { gadgetTicker?.cancel(); gadgetAudio?.close(); gadgetAudio = null; phoneLink?.close(); phoneLink = null; gadgetTalking = false }
    /** Start the link if the owner switched it on and it is not running: at launch, and when Bluetooth comes back. */
    private fun resumePhoneLink() {
        // Not while another setup holds the Bluetooth server: one at a time.
        if (!phoneLinkOn || phoneLink != null || pairing != null || store.sdkToken() == null) return
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) != PackageManager.PERMISSION_GRANTED) return
        if (!getSystemService(android.bluetooth.BluetoothManager::class.java).adapter.isEnabled) return
        startGadgetLink()
    }
    private fun startGadgetLink(fresh: Boolean = false) {
        if (store.sdkToken() == null) { screen.showNotice("Install your SDK token securely over USB first."); return }
        pairingWindow?.cancel(); pairing?.close(); pairing = null; stopPhoneLink()
        var prompt: android.app.AlertDialog? = null
        // fresh: a diagnostic. The r1 poses as a gadget Muse has never seen and stores nothing the phone sends, so the
        // real pairing is untouched. It only shows whether a phone gets as far as handing over a token.
        val identity = if (!fresh) store.identity else DeviceIdentity(ByteArray(6).also(java.security.SecureRandom()::nextBytes)
            .also { it[0] = ((it[0].toInt() or 2) and 0xfe).toByte() }.joinToString(":") { "%02x".format(it.toInt() and 255) })
        val server = PairingServer(this, identity, store::sdkToken, { credentials ->
            if (fresh) { android.util.Log.i("Gadget", "fresh test: the phone handed over a token pair (not stored)"); false }
            else try { store.save(credentials); runOnUiThread { repairPairingRequested = false; screen.clearNotice(); disconnect(); connect() }; true } catch (_: Exception) { false }
        }, { value -> android.util.Log.i("Gadget", "setup: $value"); runOnUiThread {
            stayAwake()
            if (value == "confirm_required") {
                prompt?.dismiss()
                prompt = MuseAlertDialogBuilder(this).setTitle("Pair with Muse").setMessage("Your phone is asking to set up this r1.")
                    .setPositiveButton("Confirm") { _, _ -> phoneLink?.press() }.setNegativeButton("Cancel") { _, _ -> phoneLink?.dismiss() }
                    .setCancelable(false).show()
            } else if (value == "auth_ok" || value.startsWith("error") || value.endsWith("failed")) prompt?.dismiss()
        } }, if (fresh) ({ null }) else store::gadgetKey, if (fresh) ({ _ -> }) else store::saveGadgetKey, { getSystemService(android.os.BatteryManager::class.java).getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY) }, if (fresh) ({ null }) else store::credentials,
            saveTokens = { access, refresh -> if (fresh) false else try {
                val old = store.credentials()
                if (old == null) false else { store.save(DeviceCredentials(old.deviceId, access, refresh, old.apiUrlV2, old.noiseHost))
                    connection?.adopt(access, refresh); android.util.Log.i("Gadget", "token pair updated by the phone"); true }
            } catch (_: Exception) { false } },
            saveGadget = { credentials, proofKey, tokenOnly ->
                if (fresh) {
                    android.util.Log.i("Gadget", "fresh test: the phone handed over a token pair (not stored)")
                    false
                } else try {
                    store.saveGadget(credentials, proofKey, tokenOnly)
                    runOnUiThread { repairPairingRequested = false; disconnect(); connect() }
                    true
                } catch (_: Exception) {
                    false
                }
            })
        val session = server.gadget!!
        gadgetAudio?.close(); gadgetTicker?.cancel()
        val audio = dev.cameronpak.muser1.gadget.GadgetAudio(session) { on -> android.util.Log.i("Gadget", "speaker $on"); runOnUiThread { stayAwake(); gadgetSpeaking = on
            // While the reply plays, the avatar speaks; when it ends, it rests.
            if (on) { gadgetTurnAt = android.os.SystemClock.elapsedRealtime(); updateStatus("MUSE IS SPEAKING") }
            else { updateStatus("READY"); if (hasConversation) renderConversation() else screen.showIdle() } } }
        gadgetAudio = audio
        session.listener = object : dev.cameronpak.muser1.gadget.GadgetSession.Listener {
            override fun proved(matched: Boolean) { android.util.Log.i("Gadget", "token proof matched=$matched"); if (matched) { runOnUiThread { screen.refreshSettings(); updateTunnel() }
                if (dev.cameronpak.muser1.pairing.PhoneLinkBondPolicy.shouldAutoBond(staticBleAddress, androidRpaBonding)) {
                    scope.launch { delay(1500); server.bond() }
                } else {
                    android.util.Log.i("Gadget", "bluetooth: bond skipped (staticPublic=$staticBleAddress, rpaBonding=$androidRpaBonding)")
                }
                // The phone link is up: clear a Wi-Fi failure notice, since talking works again.
                runOnUiThread { if (!connected) { updateStatus("READY"); if (hasConversation) renderConversation() else screen.showIdle() } } } }
            override fun ready() { android.util.Log.i("Gadget", "phone session ready"); runOnUiThread { screen.refreshSettings() } }
            override fun tunnelOpened() { android.util.Log.i("Gadget", "tunnel open"); runOnUiThread {
                // Leave a direct attempt that cannot succeed, and connect through the phone.
                if (!connected && !ownNetwork()) { connection?.close(); connection = null; reconnectJob?.cancel(); reconnectJob = null; connect() } } }
            override fun tunnelClosed(state: Int) { android.util.Log.i("Gadget", "tunnel closed, state $state")
                val through = connection; tunnelInbox.execute { if (through?.viaTunnel == true) through.tunnelLost() } }
            // Off the Bluetooth thread, and in order: the connection takes its own lock to handle a message.
            override fun tunnelMessage(message: ByteArray) { val through = connection; tunnelInbox.execute { if (through?.viaTunnel == true) through.tunnelMessage(message) } }
            override fun ended() { android.util.Log.i("Gadget", "phone session ended"); runOnUiThread { gadgetTalking = false; screen.refreshSettings(); if (!connected) updateStatus(if (reconnectAttempt < 3) "CONNECTING" else "CONNECTION FAILED") } }
            override fun assistantState(state: Int) { android.util.Log.i("Gadget", "assistant state $state"); runOnUiThread { stayAwake()
                // The same screen states a Wi-Fi turn uses, so the avatar thinks and rests the same way.
                // Thinking is the avatar's own thinking animation, as on Wi-Fi: no "Working" pill, which is for long tasks.
                when (state) { 2 -> updateStatus("SENDING VOICE NOTE")
                    3 -> if (!gadgetSpeaking) updateStatus("SENDING VOICE NOTE")
                    else -> { if (!gadgetSpeaking) { updateStatus("READY"); if (hasConversation) renderConversation() else screen.showIdle() }
                        if (state == 5) screen.flashPill("The phone could not reach Muse", 4000) } } } }
            override fun capture(on: Boolean) { android.util.Log.i("Gadget", "microphone $on"); audio.capture(on) }
            override fun playStart(frameBytes: Int) { audio.playStart(frameBytes) }
            override fun playData(frames: ByteArray) { audio.playData(frames) }
            override fun playStop(keep: Boolean) { android.util.Log.i("Gadget", "reply stop keep=$keep"); audio.playStop(keep) }
            override fun playQueued() = audio.queued()
        }
        val started = server.start()
        android.util.Log.i("Gadget", "link started=$started")
        if (started) phoneLink = server else { gadgetTicker?.cancel(); audio.close(); gadgetAudio = null }
    }

    private fun startPairing() {
        if (store.sdkToken() == null) { screen.showNotice("Install your SDK token securely over USB first."); return }
        // With the phone link on, the r1 is always open to a setup from the owner's phone: one Bluetooth server, not two.
        if (phoneLink != null) { repairPairingRequested = false
            screen.showNotice("In Muse on your phone, add a gadget.\n\nChoose ${store.identity.gadgetName}, then confirm here."); return }
        if (store.credentials() != null && !repairPairingRequested) { connect(); return }
        pairingRequested = true
        val needed = arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE)
            .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (needed.isNotEmpty()) { requestPermissions(needed.toTypedArray(), 2); return }
        if (!getSystemService(android.bluetooth.BluetoothManager::class.java).adapter.isEnabled) {
            updateStatus("TURN ON BLUETOOTH"); startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)); return
        }
        pairingWindow?.cancel()
        pairingConfirmDialog?.dismiss(); pairingConfirmDialog = null
        pairing?.close()
        pairing = PairingServer(this, store.identity, store::sdkToken, { credentials ->
            try {
                store.save(credentials)
                runOnUiThread {
                    pairingConfirmDialog?.dismiss(); pairingConfirmDialog = null
                    repairPairingRequested=false;pairingRefused=false;freshTokenWaiting=false;pairWhenSeen=false;screen.clearNotice();disconnect();connect()
                }
                true
            } catch (_: Exception) { false }
        }, { value -> runOnUiThread { updateStatus(value.replace('_', ' ').uppercase()) } },
            onConfirmPeer = { addr, respond ->
                runOnUiThread {
                    if (foreground !== this@MainActivity || isFinishing || isDestroyed) {
                        scope.launch(Dispatchers.IO) { respond(false) }; return@runOnUiThread
                    }
                    pairingConfirmDialog?.dismiss()
                    var answered = false
                    fun reply(allow: Boolean) {
                        if (answered) return
                        answered = true
                        pairingConfirmDialog = null
                        scope.launch(Dispatchers.IO) { respond(allow) }
                    }
                    wakeScreen(); stayAwake()
                    pairingConfirmDialog = MuseAlertDialogBuilder(this)
                        .setTitle("Allow pairing?")
                        .setMessage("A nearby device ($addr) is asking to pair with this r1 and receive your Muse SDK token.\n\nOnly tap Allow if you just started pairing on your phone.")
                        .setPositiveButton("Allow") { _, _ -> reply(true) }
                        .setNegativeButton("Deny") { _, _ -> reply(false) }
                        .setOnCancelListener { reply(false) }
                        .show()
                }
            },
            onRejected = {
                runOnUiThread {
                    pairingConfirmDialog?.dismiss(); pairingConfirmDialog = null
                    pairingWindowsLeft = 0
                    pairingWindow?.cancel()
                    repairPairingRequested = false
                    pairing = null
                    updateStatus("PAIRING REJECTED")
                    screen.showNotice("Pairing denied.\n\nNo credentials were shared.")
                }
            })
        if (pairing!!.start()) {
            pairingRequested = false
            // Three windows with a visible countdown. A lapsed window reopens instead of closing.
            if (pairingWindowsLeft <= 0) pairingWindowsLeft = 3
            pairingWindowsLeft--
            screen.showNotice("In Muse on your phone, add a gadget.\n\nChoose ${store.identity.bleName}.\n\nThis r1 uses its current Wi-Fi connection.\n\nListening for 2:00.")
            pairingWindow = scope.launch {
                var left = 120
                while (left > 15 && (store.credentials() == null || repairPairingRequested)) {
                    delay(15_000); left -= 15
                    if (pairing == null) return@launch // provisioned: the server closed itself
                    screen.showNotice("In Muse on your phone, add a gadget.\n\nChoose ${store.identity.bleName}.\n\nThis r1 uses its current Wi-Fi connection.\n\nRestarts in ${left / 60}:${"%02d".format(left % 60)}.")
                }
                if (store.credentials() != null && !repairPairingRequested) return@launch
                pairingConfirmDialog?.dismiss(); pairingConfirmDialog = null
                pairing?.close(); pairing = null; repairPairingRequested = false; pairWhenSeen = false
                if (pairingWindowsLeft > 0) { updateStatus("REOPENING PAIRING"); startPairing() }
                else updateStatus("PAIRING CLOSED")
            }
        }
    }

    private var reconnectJob:Job?=null
    private var reconnectAttempt=0
    private var museAsleep=false
    private val RECONNECT_WAITS=longArrayOf(2000,4000,8000,15000,20000,30000,30000)
    private var networkWatching=false
    private var lastValidatedNetwork:android.net.Network?=null
    private val connectionNetworkCallback=object:android.net.ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network:android.net.Network,caps:android.net.NetworkCapabilities) {
            if(!caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED))return
            runOnUiThread {
                if(!networkWatching || foreground!==this@MainActivity || network==lastValidatedNetwork)return@runOnUiThread
                lastValidatedNetwork=network
                // Its own network is back: leave the phone's tunnel and connect directly, which carries more.
                if (connection?.viaTunnel == true) { phoneLink?.gadget?.wantTunnel(false); disconnect(); connect(); return@runOnUiThread }
                if(!connected && connection==null) { reconnectAttempt=0;scheduleReconnect() }
            }
        }
        override fun onLost(network:android.net.Network) { runOnUiThread { if(network==lastValidatedNetwork)lastValidatedNetwork=null } }
    }
    private fun scheduleReconnect(authenticationRejected:Boolean=false) {
        if(!linkWanted || repairPairingRequested || connection!=null || reconnectJob?.isActive==true)return
        // Never give up while this screen is showing. Settle at the last wait.
        val wait=maxOf(RECONNECT_WAITS[minOf(reconnectAttempt++,RECONNECT_WAITS.size-1)],if(authenticationRejected)15000L else 0L)
        reconnectJob=scope.launch {
            delay(wait);reconnectJob=null
            if(linkWanted && connection==null)connect()
        }
    }
    private val connectionDiagnostics=mutableListOf<String>()
    @Synchronized private fun recordConnectionDiagnostic(value:String) {
        // Only stage names, HTTP codes and exception class names; never URLs, bodies or credentials.
        val safe=value.takeIf { it.matches(Regex("[A-Za-z0-9_]+")) } ?: "unknown"
        android.util.Log.i("MuseR1","connect: $safe")
        if (safe == "gadget_unpaired") runOnUiThread { forgetPairing() }
        if(safe=="account_start")connectionDiagnostics.clear()
        connectionDiagnostics.add(safe)
        if(connectionDiagnostics.size>20)connectionDiagnostics.removeAt(0)
        val edit=getSharedPreferences("connection_diagnostic",MODE_PRIVATE).edit()
            .putString("steps",connectionDiagnostics.joinToString(" > ")).putLong("checked",System.currentTimeMillis())
        if(safe.startsWith("refresh_http_"))edit.putString("last_refresh",safe)
        if(safe.startsWith("websocket_failure_") || safe.startsWith("gateway_reason_"))edit.putString("last_failure",safe)
        edit.apply()
    }
    private fun connect() {
        if(BuildConfig.DEMO)return
        if (connection != null || repairPairingRequested) return
        val credentials = store.credentials() ?: return
        // With no network of its own, this r1 asks the owner's phone to carry its Muse session, and connects through
        // that once it is open. With a network, it connects directly, and the phone carries nothing but voice.
        updateTunnel()
        val tunnelSession = phoneLink?.gadget
        val overTunnel = tunnelSession?.tunnelOpen == true && !ownNetwork()
        lateinit var current: MuseConnection
        current = MuseConnection(credentials, store.sdkToken(), { fresh -> store.save(fresh); phoneLink?.dropPhone() },
            { value -> runOnUiThread {
                if (connection !== current) return@runOnUiThread
                // While the Muse machine is asleep, keep that message steady between retries.
                if (!(museAsleep && value in setOf("Connecting", "Disconnected", "Connection lost"))) updateStatus(value.uppercase())
                if (value == "Disconnected" || value == "Connection lost") {
                    // While the device sleeps: a link that was up is brought back at once, a failed attempt waits for the next beat.
                    val lost = SleepLink.lost(dark = asleepLink && !phoneLinkOn, wasUp = connected)
                    if (lost.awakeMs > 0) sleepLock?.acquire(lost.awakeMs)
                    // A closed transport must not block connect() after the network recovers.
                    connection=null;connected=false
                    spaceLookup?.results?.complete(null)
                    stopContinuous(false);finishRecording(false)
                    sending=false;replySpeechStopped=true;speech.stop();sendJob?.cancel();turnTimeout?.cancel();transcriptFetch?.cancel()
                    transcriptPending=false
                    endBriefingRequest("Connection lost. Pull down or tap to retry.")
                    screen.refreshSettings()
                    if(hasConversation)renderConversation()
                    if(current.pairingRejected) pairingRefused = true
                    if(current.pairingRejected && freshTokenWaiting) {
                        freshTokenWaiting = false
                        screen.post { disconnect(); repairPairingRequested = true; startPairing() }
                    } else if(current.pairingRejected) {
                        screen.showNotice(if (simpleMode) funText("Muse 인증을 다시 연결해야 합니다.\n위로 밀어 설정에서 ‘Muse 다시 페어링’을 선택하세요.",
                            "Museの再ペアリングが必要です。\n上にスワイプして設定から再ペアリングしてください。",
                            "Muse pairing expired.\nSwipe up → Settings → Pair with Muse again.")
                        else funText("Muse 인증을 다시 연결해야 합니다.\n빈 배경을 길게 누르고 ‘Muse 다시 페어링’을 선택하세요.\n대화 기록과 음성 설정은 유지됩니다.",
                            "Museの再ペアリングが必要です。\n背景を長押しして「Museと再ペアリング」を選んでください。履歴と音声設定は保持されます。",
                            "Muse pairing needs renewal.\nHold the background and choose Pair with Muse again. History and voice settings are preserved."))
                    } else if (lost.retryNow) scheduleReconnect(current.authenticationRejected)
                }
            } },
            { id, text, done -> runOnUiThread {
                if (connection !== current || recording) return@runOnUiThread
                receiveReply(id, text, done)
            } },
            { text -> runOnUiThread {
                if (connection !== current || recording) return@runOnUiThread
                if (!localTranscript) receiveTranscript(text)
            } }, ::recordConnectionDiagnostic, refreshDeviceId=store.identity.nodeId,
            onOutsideCandidate = { id, text, candidate -> runOnUiThread { if (connection === current) receiveOutside(id, text, candidate) } },
            onUserMessageClassified = { id, seq, own -> runOnUiThread { if (connection === current) noteUserMessage(id, seq, own) } },
            onActivity = { code -> runOnUiThread { if (connection === current) museActivity(code) } },
            onImages = { id, paths -> runOnUiThread { if (connection === current) receiveImages(id, paths) } },
            onShowImage = { requestId, path, durationMs -> runOnUiThread { if (connection === current) showMuseImage(current, requestId, path, durationMs) } },
            onExtra = { kind, data -> runOnUiThread { if (connection === current) receiveExtra(current, kind, data) } },
            onClock = { requestId, command, params -> runOnUiThread { if (connection === current) museClock(current, requestId, command, params) } },
            onCommand = { requestId, command, params -> runOnUiThread { if (connection === current) museCommand(current, requestId, command, params) } },
            onCallUser = { id, text -> runOnUiThread { if (connection === current) receiveCallUser(id, text) } },
            onCall = { ownCall(5_000) },
            onOptions = { messageId, widgetId, labels -> val dark = asleepLink; runOnUiThread { wakeScreen() }; screen.postDelayed({
                if (connection !== current) return@postDelayed
                stayAwake()
                screen.showOptions(labels) { index ->
                    // As the SDK does: send the original label, tagged with which choice it was.
                    sendTypedMessage(labels[index], plainConversation = true, origin = org.json.JSONObject()
                        .put("kind", "options_widget").put("widget_id", widgetId).put("message_id", messageId)
                        .put("option_index", index).put("interaction_id", java.util.UUID.randomUUID().toString()))
                }
            }, if (dark) 1500L else 0L) },
            tunnel = if (overTunnel) ({ message -> tunnelSession?.tunnelSend(message) == true }) else null,
            tunnelMax = { tunnelSession?.tunnelMax ?: 0 },
            onOwnTurnAcked = { id -> runOnUiThread { rememberOwnTurnId(id) } })
        lastOwnSendAt = 0L; lastForeignUserAt = 0L; lastForeignUserSeq = 0L; lastOwnUserSeq = 0L
        current.seedOwnUserIds(ownUserTurnIds)
        connection = current
        current.voiceReplies = museVoice
        scope.launch {
            try {
                withContext(Dispatchers.IO) { current.connect() }
                if (connection !== current) return@launch
                connected = true;connectedAt=android.os.SystemClock.elapsedRealtime();museAsleep=false;reconnectAttempt=0;reconnectJob?.cancel();reconnectJob=null
                updateStatus("READY")
                screen.refreshSettings()
                if (hasConversation) renderConversation() else screen.showIdle()
                sendPendingPhoto()
                noteRetry?.cancel(); noteRetry = scope.launch { delay(2500); sendWaitingNotes() }
                // Pull the paired Muse's own avatar and show it.
                screen.refreshAvatar()
                maybeShowWalkthrough()
                // Check now, then every few minutes while connected. A changed avatar shows up by itself.
                avatarSyncJob?.cancel()
                scope.launch(Dispatchers.IO) { UpdateCheck.run(applicationContext)?.let { version -> runOnUiThread { screen.flashPill("Update $version is out. See Settings", 8000) } } }
                avatarSyncJob = scope.launch(Dispatchers.IO) {
                    while (isActive && connection === current) {
                        AvatarSync.sync(applicationContext, current) { runOnUiThread { screen.refreshAvatar() } }
                        delay(AVATAR_CHECK_MS)
                    }
                }
            } catch (_: Exception) {
                if (connection === current) {
                    connection = null; connected = false
                    // The first attempt often fails. The Muse gateway answers 502 for a while, so keep
                    // retrying quietly before showing the error.
                    val asleep = current.vmState.equals("SUSPENDED", ignoreCase = true)
                    museAsleep = asleep
                    if (asleep) {
                        updateStatus("MUSE IS ASLEEP")
                        if (!hasConversation) screen.showNotice("Your Muse is asleep.\n\nOpen Muse on your phone to wake it. This r1 keeps trying and connects by itself.")
                    } else if (reconnectAttempt < 3) updateStatus("CONNECTING")
                    else { updateStatus("CONNECTION FAILED"); if (!gadgetReady) screen.showNotice(if (simpleMode) "Couldn't connect to Muse.\nStill trying. Swipe up → Settings for Wi-Fi." else "Couldn't connect to Muse.\n\nStill trying. Hold the empty background to check Wi-Fi.") }
                    if (SleepLink.lost(dark = asleepLink && !phoneLinkOn, wasUp = false).retryNow) scheduleReconnect()
                }
            }
        }
    }

    private fun beginRecording() {
        stayAwake()
        if (continuous) { stopContinuous(); return }
        startCapture(false)
    }

    private fun startCapture(automatic: Boolean) {
        if(funModes.mode=="practice" && store.elevenLabs()==null){screen.showNotice(funText("음성 회화 연습에는 ElevenLabs 음성 인식 설정이 필요합니다. 키보드로도 연습할 수 있습니다.","音声練習にはElevenLabsの設定が必要です。文字でも練習できます。","Voice practice needs ElevenLabs speech recognition. You can also practice with the keyboard."));return}
        if (!historyLoaded || recording || languageDialog?.isShowing == true || controls?.isShowing == true || clearDialog?.isShowing == true) return
        // The side button starts a normal turn; abandon any pending briefing request first.
        if (briefingRequestActive) sendJob?.cancel()
        endBriefingRequest()
        if (!connected || sending) {
            if (!connected) screen.showNotice(if (store.credentials() == null) "Pair this r1 with Muse on your phone first."
                else if (simpleMode) "Not connected.\nSwipe up → Settings to reconnect."
                else "Not connected.\nHold the empty background to reconnect.")
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1); return
        }
        speech.stop()
        lateinit var capture: VoiceRecorder
        capture = VoiceRecorder({ runOnUiThread {
            if (recorder === capture) recordingLimitReached()
        } }, { runOnUiThread {
            if (recorder === capture) { stopContinuous(false); finishRecording(false); updateStatus("MICROPHONE ERROR") }
        } }, automatic)
        recorder = capture
        try {
            capture.start(); recording = true
            transcriptFetch?.cancel()
            transcriptPending = false
            turn++
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            updateStatus(if (automatic) "● 마이크 켜짐 · 말이 끝나면 자동 번역" else "LISTENING")
            screen.showRecording(history)
        } catch (_: Exception) { recorder = null; updateStatus("MICROPHONE UNAVAILABLE") }
    }

    internal fun sideButtonNotice(text: String) { screen.showNotice(text) }

    internal val hasPlayback get() = speech.hasPlayback

    internal fun beginSideButtonRecording(pressedAt: Long = android.os.SystemClock.uptimeMillis()): Boolean {
        if (inCall) return false          // the call has the microphone
        // Wi-Fi to Muse comes first: it carries cards, pictures and text. The phone link takes over when it is down.
        // Voice over the phone link is quicker than a recording sent through the tunnel, so a turn still goes that way.
        if (gadgetReady && (!connected || connection?.viaTunnel == true) && !recording) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false
            stopReplySpeech(); gadgetTalking = true; gadgetTurnAt = android.os.SystemClock.elapsedRealtime()
            android.util.Log.i("Gadget", "talk down"); stayAwake(); phoneLink?.gadget?.talkDown(); updateStatus("LISTENING"); return true
        }
        if (gadgetApps.isRunning) {
            sideButtonAppControl = true
            gadgetApps.onButton(
                dev.cameronpak.muser1.gadgetapps.Gadget.BUTTON_PRIMARY,
                dev.cameronpak.muser1.gadgetapps.Gadget.BTN_DOWN,
            )
            val delayMs = (pressedAt + 2_000 - android.os.SystemClock.uptimeMillis()).coerceAtLeast(0)
            window.decorView.postDelayed(sideButtonAppExit, delayMs)
            return true
        }
        if (deskClock?.isShowing == true) { closeDeskClock(); return false }
        if (clockDialog?.isShowing == true) return false
        if (hasPlayback) { stopContinuous(false); stopReplySpeech() }
        if (continuous) { stopContinuous(); return false }
        when {
            !hasWindowFocus() || languageDialog?.isShowing == true || controls?.isShowing == true || clearDialog?.isShowing == true ->
                sideButtonNotice("Close the dialog, then hold the side button to talk.")
            !historyLoaded -> sideButtonNotice("Display history is still loading. Try holding again in a moment.")
            recording -> sideButtonNotice("A recording is already in progress.")
            sending -> sideButtonNotice("Muse is still preparing your reply. Try holding again after it arrives.")
            else -> { beginRecording(); sideButtonRecording = recording; return recording }
        }
        return false
    }

    internal fun finishSideButtonRecording(send: Boolean) {
        if (gadgetTalking) { gadgetTalking = false; android.util.Log.i("Gadget", "talk up"); phoneLink?.gadget?.talkUp(); updateStatus("SENDING VOICE NOTE"); return }
        if (sideButtonAppControl) {
            sideButtonAppControl = false
            window.decorView.removeCallbacks(sideButtonAppExit)
            if (gadgetApps.isRunning) gadgetApps.onButton(
                dev.cameronpak.muser1.gadgetapps.Gadget.BUTTON_PRIMARY,
                dev.cameronpak.muser1.gadgetapps.Gadget.BTN_UP,
            )
            return
        }
        finishRecording(send)
    }

    internal fun adjustMediaVolume(steps: Int) {
        val audio = getSystemService(AudioManager::class.java)
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val min = audio.getStreamMinVolume(AudioManager.STREAM_MUSIC)
        val current = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, (current.toLong() + steps).coerceIn(min.toLong(), max.toLong()).toInt(), 0)
        val volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        screen.showVolume(volume, max)
    }

    internal fun prepareForLock() {
        stopContinuous(false)
        finishRecording(false)
        speech.stop()
        releaseScreenAwake()
    }

    private fun recordingLimitReached() {
        if (!sideButtonRecording) { finishRecording(true); return }
        // Stop the microphone, but keep the capped audio cancellable until button release.
        cappedVoiceNote = recorder?.finish(); recorder = null
        updateStatus("RELEASE TO SEND")
        screen.showNotice("60-second limit reached.\n\nRelease to send.\nTurn the wheel to discard and adjust volume.")
    }

    private fun finishRecording(send: Boolean) {
        if (!recording) return
        recording = false
        sideButtonRecording = false
        val wav = cappedVoiceNote ?: recorder?.finish()
        cappedVoiceNote = null; recorder = null
        releaseScreenAwake()
        if (!send || wav == null) {
            if (hasConversation) renderConversation() else screen.showIdle()
            updateStatus(if (send) "HOLD A LITTLE LONGER" else "READY")
            if (continuous && send) scheduleListening()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        screen.markVoiceUsed()
        startVoiceTurn()
        val current = connection
        val thisTurn = turn
        sendJob = scope.launch {
            try {
                val eleven = store.elevenLabs()
                if (eleven != null) {
                    updateStatus(UiText.text(this@MainActivity, "${tr(activeLanguageMode.input.label)} 음성 인식 중", "${tr(activeLanguageMode.input.label)} 音声認識中", "Transcribing ${tr(activeLanguageMode.input.label)}"))
                    val text = ElevenLabsClient(eleven).transcribe(wav, activeLanguageMode.input.code)
                    ensureActive()
                    if (connection !== current || turn != thisTurn) return@launch
                    receiveTranscript(text)
                    if (funModes.mode!="practice" && handleLocalClock(text, true)) return@launch
                    startReplyWaiting()
                    withContext(Dispatchers.IO) { checkNotNull(current).sendText(if(funModes.mode=="practice") practicePayload(text) else activeLanguageMode.message(text)) }
                } else {
                    startReplyWaiting()
                    val userId = withContext(Dispatchers.IO) { checkNotNull(current).sendVoice(wav, "") }
                    if (connection === current && turn == thisTurn && transcriptPending) fetchTranscript(current!!, userId, thisTurn)
                }
            }
            catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                if (connection === current && turn == thisTurn) {
                    stopContinuous(false)
                    sending = false; replySpeechStopped = true; speech.stop(); transcriptPending = false; turnTimeout?.cancel()
                    releaseScreenAwake()
                    updateStatus(if (error is ElevenLabsFailure) "음성 인식 실패 (HTTP ${error.status})" else "인식·전송 실패")
                    screen.showNotice("연결 상태와 ElevenLabs API 권한·잔여 사용량을 확인한 뒤 다시 말해 주세요.")
                }
            }
        }
        turnTimeout?.cancel()
        turnTimeout = scope.launch { delay(300_000); if (sending) timeoutTurn() }
    }

    private fun showComposer(
        preset: String? = null,
        plainConversation: Boolean = false,
        photo: PhotoQuestion.Request? = null,
        spaceBuild: Boolean = false,
    ) {
        if (recording || sending || !historyLoaded || composer != null) {
            screen.showNotice(UiText.text(this, "현재 작업이 끝난 뒤 입력해 주세요.", "処理が終わってから入力してください。", "Wait for the current turn to finish.")); return
        }
        stopContinuous(); speech.stop()
        val input = android.widget.EditText(this).apply {
            setText(preset ?: if (spaceBuild) "" else typedDraft); setSelection(text.length)
            hint = if (spaceBuild) tr("Describe the Space you want")
                else UiText.text(this@MainActivity, "Muse에게 물어보세요", "Museに質問してください", "Ask Muse")
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            filters = arrayOf(android.text.InputFilter.LengthFilter(if(photo == null) 4000 else 1000))
            minLines = 2; maxLines = 4; textSize = 16f
        }
        val title = when {
            spaceBuild -> tr("Build for R1")
            photo != null -> UiText.text(this, "사진에 이어 질문", "写真に続けて質問", "Follow up on photo")
            else -> UiText.text(this, "글로 대화", "文字で会話", "Type a message")
        }
        val dialog = MuseAlertDialogBuilder(this)
            .setTitle(title)
            .setView(input)
            .setNeutralButton(UiText.text(this, "입력 언어", "入力言語", "Language"), null)
            .setNegativeButton(UiText.text(this, "닫기", "閉じる", "Close"), null)
            .setPositiveButton(UiText.text(this, "보내기", "送信", "Send"), null).create()
        composer = dialog
        dialog.setOnDismissListener { if (!spaceBuild) typedDraft = input.text.toString(); composer = null }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                input.requestFocus()
                getSystemService(android.view.inputmethod.InputMethodManager::class.java).showInputMethodPicker()
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val message = input.text.toString().trim()
                if (message.isBlank()) { input.error = UiText.text(this, "내용을 입력해 주세요", "内容を入力してください", "Enter a message"); return@setOnClickListener }
                val needsMuse = spaceBuild || (LocalClockCommand.parse(message, languageMode.interpreting) == null &&
                    ReminderCommand.parse(message, languageMode.interpreting) == null)
                if (((!connected || connection == null) && needsMuse) || sending || recording) {
                    input.error = UiText.text(this, "Muse 연결 후 다시 보내 주세요", "Muse接続後に再度送信してください", "Connect to Muse before sending"); return@setOnClickListener
                }
                when {
                    spaceBuild -> {
                        screen.hideOverlay()
                        sendTypedMessage(message, plainConversation = true, outgoingMessage = SpaceLookup.buildPrompt(message))
                    }
                    photo == null -> sendTypedMessage(message, plainConversation)
                    else -> { PhotoQuestion.pending = photo.copy(question = message.take(1000)); sendPendingPhoto() }
                }
                input.setText(""); dialog.dismiss()
            }
            input.requestFocus()
            dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
            input.postDelayed({ if (composer === dialog) getSystemService(android.view.inputmethod.InputMethodManager::class.java).showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT) }, 150)
        }
        dialog.show()
    }

    /** Ends a pending briefing request and reports why, unless it already finished. */
    private fun endBriefingRequest(error: String? = null) {
        if (!briefingRequestActive) return
        // The display command can complete the briefing before the turn's text reply arrives.
        val requestError = error.takeUnless { briefingCommandReceived }
        briefingRequestActive = false
        briefingCommandReceived = false
        briefingReplyBuffer.clear()
        sending = false
        turnTimeout?.cancel()
        connection?.finishTurn()
        screen.setBriefing(latestBriefing, loading = false, error = requestError)
    }

    private fun timeoutBriefingRequest() {
        endBriefingRequest(BriefingHeader.timeoutNotice(latestBriefing?.updatedAt, System.currentTimeMillis()))
    }

    private fun requestBriefing(
        prompt: String = BriefingPrompts.refresh(),
        statusLabel: String = "UPDATING BRIEFING…",
    ) {
        if (briefingRequestActive || recording) return
        if (sending) {
            screen.setBriefing(latestBriefing, loading = false, error = "Wait for the current reply to finish.")
            return
        }
        val current = connection
        if (!connected || current == null) {
            screen.setBriefing(latestBriefing, loading = false, error = "Connect to Muse to generate today's briefing.")
            return
        }
        briefingRequestActive = true
        briefingCommandReceived = false
        briefingReplyBuffer.clear()
        sending = true
        transcriptPending = false
        lastOwnSendAt = android.os.SystemClock.elapsedRealtime()
        screen.setBriefing(latestBriefing, loading = true, error = null, statusLabel = statusLabel)
        sendJob = scope.launch {
            try {
                withContext(Dispatchers.IO) { current.sendText(prompt) }
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                if (connection === current && briefingRequestActive) endBriefingRequest("Couldn't reach Muse. Pull down or tap to retry.")
            }
        }
        turnTimeout?.cancel()
        turnTimeout = scope.launch {
            delay(90_000)
            timeoutBriefingRequest()
        }
    }

    private fun sendTypedMessage(
        message: String,
        plainConversation: Boolean = false,
        origin: org.json.JSONObject? = null,
        outgoingMessage: String? = null,
        onResult: ((Boolean) -> Unit)? = null,
    ) {
        // A tap from the briefing page starts a normal turn; abandon any pending briefing request
        // and stop its send, so two sendChat streams cannot race over the reply tracker.
        if (briefingRequestActive) {
            sendJob?.cancel()
            endBriefingRequest()
        }
        if (recording || (sending && !briefingRequestActive)) {
            screen.showNotice(UiText.text(this, "현재 작업이 끝난 뒤 입력해 주세요.", "処理が終わってから入力してください。", "Wait for the current turn to finish."))
            onResult?.invoke(false)
            return
        }
        if (funModes.mode!="practice" && !plainConversation && handleLocalClock(message, false)) { onResult?.invoke(true); return }
        val current = connection ?: run { onResult?.invoke(false); return }
        activeLanguageMode = if (plainConversation) languageMode.copy(interpreting = false) else languageMode
        localTranscript = true
        replySpeechStopped=false
        resetReplyStream()
        activeTurn = ConversationTurn(translationTarget = if (activeLanguageMode.interpreting) activeLanguageMode.target.label else null).also { it.user = message; history.add(it) }
        sending = true; transcriptPending = false; lastOwnSendAt = android.os.SystemClock.elapsedRealtime()
        historyStore.save(history); screen.jumpToLatest(); renderConversation()
        updateStatus(UiText.text(this, "Muse에 전송 중", "Museに送信中", "Sending to Muse"))
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        startReplyWaiting()
        val payload = outgoingMessage ?: if (funModes.mode == "practice" && !plainConversation) practicePayload(message)
            else activeLanguageMode.message(message)
        sendJob = scope.launch {
            try {
                withContext(Dispatchers.IO) { current.sendText(payload, origin) }
                onResult?.invoke(true)
            } catch (error: Exception) {
                onResult?.invoke(false)
                currentCoroutineContext().ensureActive()
                if (connection === current) {
                    sending = false; replySpeechStopped = true; speech.stop(); turnTimeout?.cancel()
                    releaseScreenAwake()
                    updateStatus("SEND FAILED")
                    screen.showNotice(UiText.text(this@MainActivity, "전송을 확인하지 못했습니다. 자동 재전송하지 않습니다.", "送信を確認できませんでした。自動再送はしません。", "Delivery could not be confirmed. No automatic retry."))
                }
            }
        }
        turnTimeout?.cancel()
        turnTimeout = scope.launch { delay(180_000); if (sending) timeoutTurn() }
    }

    private fun sendPendingPhoto() {
        if (!connected || !historyLoaded || sending || recording || foreground !== this) return
        val request = PhotoQuestion.pending ?: return
        val current = connection ?: return
        PhotoQuestion.pending = null
        PhotoQuestion.last = request
        speech.stop()
        activeLanguageMode = languageMode.copy(interpreting = true, target = request.replyLanguage)
        localTranscript = true
        replySpeechStopped=false
        resetReplyStream()
        // Keep the photo so the conversation can show it as an instant-photo card, as the Charm does.
        val snapshot = if (simpleMode) runCatching { java.io.File(mediaDir, "photo-" + System.currentTimeMillis() + ".img").also { it.writeBytes(request.jpeg) }.name }.getOrNull() else null
        activeTurn = ConversationTurn().also { it.user = (if (snapshot != null) "[[r1_photo:$snapshot]] " else UiText.text(this, "[사진] ", "[写真] ", "[Photo] ")) + request.question; history.add(it) }
        sending = true; transcriptPending = false; lastOwnSendAt = android.os.SystemClock.elapsedRealtime()
        historyStore.save(history); screen.jumpToLatest(); renderConversation()
        updateStatus(UiText.text(this, "사진을 Muse에 전송 중", "写真をMuseに送信中", "Sending photo to Muse"))
        startReplyWaiting()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        sendJob = scope.launch {
            try { withContext(Dispatchers.IO) { current.sendPhoto(request.jpeg, request.question) } }
            catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                if (connection === current) {
                    sending = false; replySpeechStopped = true; speech.stop(); turnTimeout?.cancel()
                    releaseScreenAwake()
                    updateStatus("PHOTO SEND FAILED")
                    screen.showNotice(UiText.text(this@MainActivity, "사진 전송을 확인하지 못했습니다. 자동으로 재전송하지 않습니다.", "写真の送信を確認できませんでした。自動再送はしません。", "Photo delivery could not be confirmed. It will not be resent automatically."))
                }
            }
        }
        turnTimeout?.cancel()
        turnTimeout = scope.launch { delay(180_000); if (sending) timeoutTurn() }
    }

    private fun startVoiceTurn() {
        activeLanguageMode = if(funModes.mode=="practice")languageMode.copy(interpreting=false,input=funModes.language) else languageMode
        localTranscript = store.elevenLabs() != null
        replySpeechStopped=false
        resetReplyStream()
        activeTurn = ConversationTurn(translationTarget = if (activeLanguageMode.interpreting) activeLanguageMode.target.label else null).also { history.add(it) }
        sending = true; transcriptPending = true; lastOwnSendAt = android.os.SystemClock.elapsedRealtime()
        historyStore.save(history)
        screen.jumpToLatest()
        renderConversation(); updateStatus("SENDING VOICE NOTE")
    }

    private fun fetchTranscript(current: MuseConnection, userId: String?, thisTurn: Long) {
        transcriptFetch = scope.launch {
            // History may be forbidden while live STT still arrives. Bound both paths together.
            withTimeoutOrNull(30_000) {
                var pollHistory = userId != null
                repeat(15) {
                    val text = if (pollHistory) {
                        try { withContext(Dispatchers.IO) { current.userTranscript(userId!!) } }
                        catch (_: Exception) {
                            currentCoroutineContext().ensureActive()
                            pollHistory = false
                            null
                        }
                    } else null
                    if (connection !== current || recording || turn != thisTurn) return@withTimeoutOrNull
                    if (!text.isNullOrBlank()) {
                        receiveTranscript(text); return@withTimeoutOrNull
                    }
                    delay(2_000)
                }
            }
            if (connection === current && !recording && turn == thisTurn && transcriptPending) {
                transcriptPending = false
                renderConversation()
            }
        }
    }

    internal fun conversationWheel(event: KeyEvent): Boolean {
        lastInteraction=android.os.SystemClock.elapsedRealtime()
        if (!hasWindowFocus() || clockDialog != null || composer?.isShowing == true ||
            quickDialog?.isShowing == true || controls?.isShowing == true) return false
        if (event.keyCode !in intArrayOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN)) return false
        if (gadgetApps.isRunning) {
            if (event.action == KeyEvent.ACTION_DOWN) gadgetApps.onKnob(
                if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP) 1 else -1,
            )
            return true
        }
        return screen.scrollConversation(if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP) -1 else 1,
            event.action == KeyEvent.ACTION_DOWN)
    }

    override fun dispatchGenericMotionEvent(event: android.view.MotionEvent): Boolean {
        if (event.action == android.view.MotionEvent.ACTION_SCROLL && hasWindowFocus() && clockDialog == null) {
            val delta = event.getAxisValue(android.view.MotionEvent.AXIS_VSCROLL).let {
                if (it != 0f) it else event.getAxisValue(android.view.MotionEvent.AXIS_SCROLL)
            }
            if (delta != 0f && gadgetApps.isRunning) {
                gadgetApps.onKnob(if (delta > 0) 1 else -1)
                return true
            }
            if (delta != 0f && screen.scrollConversation(if (delta > 0) -1 else 1, true)) return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        lastInteraction=android.os.SystemClock.elapsedRealtime()
        if (conversationWheel(event)) return true
        // The accessibility service owns this gesture globally. Never record via a second path.
        if (event.keyCode == KeyEvent.KEYCODE_PAIRING) {
            if (event.action == KeyEvent.ACTION_UP && SideButtonService.instance == null)
                sideButtonNotice(if (simpleMode) "Enable Side button controls in Swipe up → Settings."
                    else "Enable Side button controls in Android accessibility settings.\n\nOpen device controls, then Side button settings. You can still hold the character to talk.")
            return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_MENU) {
            if (event.action == KeyEvent.ACTION_UP) showControls()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun disconnect() {
        reconnectJob?.cancel();reconnectJob=null;reconnectAttempt=0
        spaceLookup?.results?.complete(null)
        continuous = false; resumeListening?.cancel(); sendJob?.cancel()
        if (recording) finishRecording(false)
        connected = false; sending = false; museBusy = false; replySpeechStopped=true; speech.stop(); turnTimeout?.cancel(); transcriptFetch?.cancel(); gadgetTalking = false
        lastOwnSendAt = 0L; lastForeignUserAt = 0L; lastForeignUserSeq = 0L; lastOwnUserSeq = 0L
        transcriptPending = false
        endBriefingRequest("Connection lost. Pull down or tap to retry.")
        if (::screen.isInitialized) screen.refreshSettings()
        if (hasConversation && !recording) renderConversation()
        releaseScreenAwake();val previous=connection;connection=null;previous?.close()
    }
    /** A turn timed out. The link stays up while the screen rests, so a late answer or a wake-up still arrives. */
    private fun timeoutTurn() {
        if (asleepLink) { sending = false; replySpeechStopped = true; speech.stop(); transcriptPending = false; connection?.finishTurn(); releaseScreenAwake() }
        else disconnect()
        timeoutBriefingRequest()
        updateStatus("REPLY TIMED OUT")
    }
    override fun onPause() {
        if (gadgetApps.isRunning) gadgetApps.onScreenChanged(false)
        speech.cancelWarmup()
        reconnectJob?.cancel();reconnectJob=null
        if(networkWatching) {
            networkWatching=false;lastValidatedNetwork=null
            getSystemService(android.net.ConnectivityManager::class.java).unregisterNetworkCallback(connectionNetworkCallback)
        }
        networkStatus.stop()
        closeDeskClock()
        if(batteryRegistered){unregisterReceiver(batteryReceiver);batteryRegistered=false}
        quickButton.removeCallbacks(playbackControls)
        clockStatus.removeCallbacks(clockStatusTicker)
        clockPanel?.pause()
        displayLanguagePopup?.dismiss()
        stopContinuous(false)
        SideButtonService.instance?.activityPaused(this)
        screen.hideVolume()
        if (foreground === this) foreground = null
        super.onPause()
    }
    override fun onStop() {
        wokeFromStop = true
        // Nothing is seen from here on. A clip left looping keeps the video hardware busy, and that alone stops
        // the device from sleeping (the kernel names mdp_lock as what aborted every suspend).
        if (::screen.isInitialized) screen.restVideo(true)
        settingsDialog?.dismiss()
        quickDialog?.dismiss()
        composer?.dismiss()
        PhotoQuestion.pending = null
        sensors.unregisterListener(shakeListener)
        shake.reset()
        languageDialog?.dismiss()
        clearDialog?.dismiss()
        controls?.dismiss(); pairingConfirmDialog?.dismiss(); pairingConfirmDialog = null; pairingWindow?.cancel(); finishRecording(false); speech.stop(); pairing?.close(); pairing = null; bluetoothPage?.stop()
        // Going to the camera is not leaving. Dropping the connection there meant a pause and
        // "Connecting" on the way back.
        // Same when the screen goes dark. A partial wake lock keeps the processor up so the link and
        // its keep-alive survive. It is released when the screen returns.
        val camera = leftForCamera || cameraFromService // the service's side-button camera must not drop the link either
        val dark = simpleMode && !camera && (sleepRequested || !getSystemService(android.os.PowerManager::class.java).isInteractive)
        if (dark) {
            asleepLink = true
            if (sleepLock == null) sleepLock = getSystemService(android.os.PowerManager::class.java).newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "muser1:link").apply { setReferenceCounted(false) }
            // The lock is held only long enough to finish what is under way; a beat looks after the
            // link while the device sleeps (SleepLink). The phone link, when present, keeps it as before.
            if (phoneLinkOn) sleepLock?.acquire(12 * 60 * 60_000L)
            else { sleepLock?.acquire(SleepLink.RECONNECT_AWAKE_MS); scheduleBeat() }
            dimJob?.cancel()
            if (connection == null) scheduleReconnect()
        } else if (!camera) { disconnect(); scope.coroutineContext.cancelChildren() }
        super.onStop()
    }
    override fun onDestroy() {
        stopPhoneLink(); cancelBeat()
        if (Build.VERSION.SDK_INT >= 33) backCallback?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
        sleepLock?.takeIf { it.isHeld }?.release(); settingsDialog?.dismiss();pairingConfirmDialog?.dismiss();clockDialog?.dismiss();speech.close(); scope.cancel(); super.onDestroy()
    }
    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        clockPanel?.permissionResult(code,results)
        if (::screen.isInitialized && results.isNotEmpty()) screen.onTodayPermissionResult(code)
        if (code == 2 && results.all { it == PackageManager.PERMISSION_GRANTED }) startPairing()
        if (code == 3 && results.isNotEmpty() && results.all { it == PackageManager.PERMISSION_GRANTED }) togglePhoneLink()
    }

    companion object {
        internal var foreground: MainActivity? = null
            private set

        /** Set by SideButtonService when its tap opens the camera: onStop must keep the link, like leftForCamera. */
        internal var cameraFromService = false

        /** Shortcut queued by SideButtonService double-tap when returning to the home screen. */
        @Volatile internal var pendingShortcut: String? = null
    }
}
