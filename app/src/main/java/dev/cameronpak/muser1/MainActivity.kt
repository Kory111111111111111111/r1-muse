package dev.cameronpak.muser1

import android.Manifest
import android.app.Activity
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
        // Local change: while a turn is out with Muse, the screen shows its "working" clip (at the laptop).
        set(value) { field = value; if (!value) clearReplyWaiting(); if (::screen.isInitialized) screen.setWorking(value || museBusy) }
    /** Local addition: Muse reports it is working (a lookup after "one sec", a task from the phone). */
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
        DisplayLanguage.KO -> "ko"; DisplayLanguage.JA -> "ja"; DisplayLanguage.EN -> "en"
    }
    private fun replyLanguage() = if (activeLanguageMode.interpreting) activeLanguageMode.target.code!!
        else if (funModes.mode == "practice") funModes.language.code!! else displaySpeechLanguage() // local change: was always Korean
    private fun resetReplyStream() {
        clearReplyWaiting(); replyStarted = false; replyStreams.clear(); speech.cancelWarmup()
    }
    private fun clearReplyWaiting() { waitingJob?.cancel(); waitingJob = null }
    private fun startReplyWaiting() {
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
    private var pairingWindow: Job? = null
    private var pairingWindowsLeft = 0 // Local addition: a lapsed window reopens instead of dying quietly.
    private var doctorKeymapTested = false // Local addition: the Setup check's side-button probe ran this session.
    private var turnTimeout: Job? = null
    private var transcriptFetch: Job? = null
    private var controls: android.app.Dialog? = null
    private var clearDialog: AlertDialog? = null
    private var pairingConfirmDialog: AlertDialog? = null
    private var composer: AlertDialog? = null
    private var typedDraft = ""
    private var quickDialog: AlertDialog? = null
    private lateinit var quietButton: android.widget.ImageButton
    private lateinit var quickButton: Button
    private lateinit var cameraButton: android.widget.ImageButton
    private lateinit var keyboardButton: android.widget.ImageButton
    private lateinit var settingsButton: android.widget.ImageButton
    private var settingsDialog:MuseSettingsDialog?=null
    private var returnToSettings=false
    private var quietMode = false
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
        clockStatus.contentDescription = summary + UiText.text(this, " Â· ì•ŒëžŒÂ·íƒ€ì´ë¨¸ ì—´ê¸°", " Â· ã‚¢ãƒ©ãƒ¼ãƒ ãƒ»ã‚¿ã‚¤ãƒžãƒ¼ã‚’é–‹ã", " Â· Open alarms and timers")
    }
    private var deskClock: DeskClockDialog? = null
    private var charging = false
    private var wasCharging = false
    private var lastHotPill = -1_000_000L
    private var lastLowPill = -1_000_000L
    private var wokeFromStop = true
    private var leftForCamera = false // also set for Android's own settings screens

    // Local addition: in simple mode the screen dims after a short while, then switches off. The
    // Muse connection stays up behind the dark screen (see onStop), so the R1 can still be reached:
    // a message from Muse lights the screen again, and so does the side button.
    private var dimJob: Job? = null
    private var resting = false
    /** True while the screen is off and this activity keeps its Muse connection in the background. */
    private var asleepLink = false
    private var sleepRequested = false
    private var sleepLock: android.os.PowerManager.WakeLock? = null
    private val linkWanted get() = foreground === this || asleepLink
    private val busy get() = recording || sending || museBusy || speech.hasPlayback
    private fun setBrightness(level: Float) { window.attributes = window.attributes.apply { screenBrightness = level } }
    internal fun stayAwake() {
        if (!simpleMode) return
        resting = false; sleepRequested = false
        setBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (::screen.isInitialized) screen.keepScreenOn = true
        dimJob?.cancel()
        dimJob = scope.launch {
            // Screen timeout from Settings > Appearance (default 2 min; 0 = never): dim for the last part, then off.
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
        // Local addition: gadget apps first (the launcher), then Android's own launchable apps.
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
            else rows.add(SettingsRow("Gadget apps", "Stop the running app", value = { if (gadgetApps.isRunning) "available" else "none running" }, icon = "sliders", kind = RowKind.ACTION) {
                gadgetApps.stopFromUi(dev.cameronpak.muser1.gadgetapps.Gadget.STOP_USER); screen.refreshSettings()
            })
            if (apps.isEmpty()) rows.add(SettingsRow("Android", "No apps found", kind = RowKind.ACTION) {}) else
                apps.forEach { (label, name) -> rows.add(SettingsRow("Android", label, kind = RowKind.NAV) {
                    packageManager.getLaunchIntentForPackage(name)?.let { leftForCamera = true; runCatching { startActivity(it) } } }) }
            rows
        }, { screen.hideOverlay() }, "Apps"))
    }
    private fun openBluetooth() { val page = bluetooth(); screen.showOverlay(page.view); page.start() }
    private fun screenTimeoutLabel() = when (val s = getSharedPreferences("gadget_ui", MODE_PRIVATE).getInt("screen_timeout", 120)) {
        0 -> "Never"; 30 -> "30 secs"; 60 -> "1 min"; 120 -> "2 mins"; else -> "${s / 60} mins" }
    private var lockJob: Job? = null
    internal fun toggleRest(): Boolean {
        if (!simpleMode) return false
        // As on the Charm: a tap locks (the Muse stands back under a padlock), then the screen goes dark; a tap while
        // the padlock shows unlocks again.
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
        funStatus.text=if(funModes.mode=="practice") funText("íšŒí™” ì—°ìŠµ","ä¼šè©±ç·´ç¿’","Practice")+" Â· "+funModes.language.label+" â–¾"
            else funText("ë³´ë¬¼ì°¾ê¸°","å®æŽ¢ã—","Treasure hunt")+" Â· "+huntLabel()+" â–¾"
    }
    private fun huntLabel()=arrayOf(
        funText("ë¹¨ê°„ ë¬¼ê±´","èµ¤ã„ã‚‚ã®","Something red"),funText("ë™ê·¸ëž€ ë¬¼ê±´","ä¸¸ã„ã‚‚ã®","Something round"),
        funText("ì‹ë¬¼","æ¤ç‰©","A plant"),funText("ì±…","æœ¬","A book"),funText("ì¤„ë¬´ëŠ¬ ë¬¼ê±´","ã—ã¾æ¨¡æ§˜ã®ã‚‚ã®","Something striped"))[funModes.mission]
    private fun endFunMode(){funModes.mode="";refreshFunStatus();stopReplySpeech()}
    private fun showHunt() {
        stopContinuous(false);speech.stop();funModes.mode="hunt";refreshFunStatus()
        controls=MuseAlertDialogBuilder(this).setTitle(funText("ì¹´ë©”ë¼ ë³´ë¬¼ì°¾ê¸°","ã‚«ãƒ¡ãƒ©å®æŽ¢ã—","Camera treasure hunt"))
            .setMessage(huntLabel()+"\n\n"+funText("ì£¼ë³€ì˜ ë¬¼ê±´ì„ ì°ì–´ Museì—ê²Œ í™•ì¸ë°›ìœ¼ì„¸ìš”. ì‚¬ì§„ ì „ì†¡ ì „ í™•ì¸í•  ìˆ˜ ìžˆìŠµë‹ˆë‹¤.","èº«è¿‘ãªã‚‚ã®ã‚’æ’®ã£ã¦Museã«ç¢ºèªã—ã¾ã—ã‚‡ã†ã€‚é€ä¿¡å‰ã«å†™çœŸã‚’ç¢ºèªã§ãã¾ã™ã€‚","Photograph a nearby object and ask Muse to check it. Review the photo before sending."))
            .setPositiveButton(funText("ì‚¬ì§„ ì°ê¸°","æ’®å½±","Take photo")){_,_->
                val lang=when(UiText.language(this)){DisplayLanguage.KO->InputLanguage.KOREAN;DisplayLanguage.JA->InputLanguage.JAPANESE;DisplayLanguage.EN->InputLanguage.ENGLISH}
                startActivity(Intent(this,CameraActivity::class.java).putExtra("hunt_prompt",FunPrompts.hunt(huntLabel(),lang)).putExtra("hunt_language",lang.name))
            }.setNeutralButton(funText("ë‹¤ë¥¸ ë¯¸ì…˜","åˆ¥ã®ãƒŸãƒƒã‚·ãƒ§ãƒ³","Another target")){_,_->funModes.mission=(funModes.mission+1)%5;showHunt()}
            .setNegativeButton(funText("ì¢…ë£Œ","çµ‚äº†","End")){_,_->endFunMode()}.show()
    }
    private fun choosePractice() {
        stopContinuous(false);speech.stop()
        controls=MuseAlertDialogBuilder(this).setTitle(funText("ì—°ìŠµí•  ì–¸ì–´","ç·´ç¿’ã™ã‚‹è¨€èªž","Practice language"))
            .setItems(arrayOf("í•œêµ­ì–´","æ—¥æœ¬èªž","English")){_,which->
                val chosen=arrayOf(InputLanguage.KOREAN,InputLanguage.JAPANESE,InputLanguage.ENGLISH)[which]
                controls=MuseAlertDialogBuilder(this).setTitle(funText("ìƒí™© ì„ íƒ Â· ì—°ìŠµ ì‹œìž‘","å ´é¢ã‚’é¸ã‚“ã§é–‹å§‹","Choose a scenario to start"))
                    .setItems(arrayOf(funText("ì¹´íŽ˜ ì£¼ë¬¸","ã‚«ãƒ•ã‚§ã§æ³¨æ–‡","Order at a cafe"),funText("ì—¬í–‰Â·ê¸¸ ë¬»ê¸°","æ—…è¡Œãƒ»é“ã‚’å°‹ã­ã‚‹","Travel / directions"),funText("ì¼ìƒ ëŒ€í™”","æ—¥å¸¸ä¼šè©±","Everyday chat"))){_,scene->
                        if(!connected || sending || recording){screen.showNotice(funText("Muse ì—°ê²° í›„ ë‹¤ì‹œ ì‹œìž‘í•´ ì£¼ì„¸ìš”.","MuseæŽ¥ç¶šå¾Œã«å†é–‹ã—ã¦ãã ã•ã„ã€‚","Connect to Muse before starting."));return@setItems}
                        funModes.language=chosen;funModes.scene=scene;funModes.mode="practice"
                        languageMode=languageMode.copy(interpreting=false);saveLanguageMode();refreshFunStatus()
                        sendTypedMessage(funText("ì—­í• ê·¹ì„ ì‹œìž‘í•´ ì¤˜.","ãƒ­ãƒ¼ãƒ«ãƒ—ãƒ¬ã‚¤ã‚’å§‹ã‚ã¦ã€‚","Let's start the role-play."))
                    }.setNegativeButton(tr("ë‹«ê¸°"),null).show()
            }.setNegativeButton(tr("ë‹«ê¸°"),null).show()
    }
    private fun showPracticeControls() {
        controls=MuseAlertDialogBuilder(this).setTitle(funText("íšŒí™” íŒŒíŠ¸ë„ˆ","ä¼šè©±ãƒ‘ãƒ¼ãƒˆãƒŠãƒ¼","Conversation partner"))
            .setMessage(funText("ì¸¡ë©´ ë²„íŠ¼ìœ¼ë¡œ ë§í•˜ê±°ë‚˜ í‚¤ë³´ë“œë¡œ ë‹µí•˜ì„¸ìš”. ì§§ì€ ë‹µë³€ê³¼ í‘œí˜„ êµì •ì„ ë°›ìŠµë‹ˆë‹¤. ë°œìŒ í‰ê°€ëŠ” í•˜ì§€ ì•ŠìŠµë‹ˆë‹¤.","ã‚µã‚¤ãƒ‰ãƒœã‚¿ãƒ³ã§è©±ã™ã‹æ–‡å­—ã§è¿”ç­”ã€‚çŸ­ã„å¿œç­”ã¨è¡¨ç¾ã®è¨‚æ­£ã‚’è¡Œã„ã¾ã™ã€‚ç™ºéŸ³æŽ¡ç‚¹ã¯ã—ã¾ã›ã‚“ã€‚","Use the side button or keyboard to reply. Get brief replies and expression corrections, not pronunciation scores."))
            .setPositiveButton(funText("ì–¸ì–´Â·ìƒí™© ë³€ê²½","è¨€èªžãƒ»å ´é¢ã‚’å¤‰æ›´","Change scenario")){_,_->choosePractice()}
            .setNeutralButton(funText("í‚¤ë³´ë“œë¡œ ë‹µí•˜ê¸°","æ–‡å­—ã§è¿”ç­”","Type reply")){_,_->showComposer()}
            .setNegativeButton(funText("ì—°ìŠµ ì¢…ë£Œ","ç·´ç¿’çµ‚äº†","End practice")){_,_->endFunMode()}.show()
    }
    private fun practicePayload(text:String)=FunPrompts.practice(funModes.language,funModes.scenarios[funModes.scene],text)
    private var batteryRegistered = false
    private lateinit var networkStatus: NetworkStatusView
    private lateinit var batteryStatus: TextView
    private fun refreshBatteryStatus() {
        if (!::batteryStatus.isInitialized) return
        val state = if (charging) {
            if (batteryPercent == 100) UiText.text(this,"ì¶©ì „ ì™„ë£Œ","å……é›»å®Œäº†","Fully charged")
            else UiText.text(this,"ì¶©ì „ ì¤‘","å……é›»ä¸­","Charging")
        } else UiText.text(this,"ë°°í„°ë¦¬","ãƒãƒƒãƒ†ãƒªãƒ¼","Battery")
        batteryStatus.text = "$state Â· ${batteryPercent}%"
        batteryStatus.contentDescription = UiText.text(this,"ë°°í„°ë¦¬","ãƒãƒƒãƒ†ãƒªãƒ¼","Battery") + " ${batteryPercent}% Â· $state"
        batteryStatus.setTextColor(if (!charging && batteryPercent <= 20) MuseTheme.accentBright(this) else MuseTheme.inkMuted)
    }
    private var lastInteraction = android.os.SystemClock.elapsedRealtime()
    /** Local addition: one avatar, the camera and the side button; everything else from the fork is hidden. */
    private val simpleMode get() = getSharedPreferences("gadget_ui", MODE_PRIVATE).getBoolean("simple", true)
    /** Local addition: replies are spoken in Muse's own voice (on unless switched off in gadget_ui/muse_voice). */
    private val museVoice get() = getSharedPreferences("gadget_ui", MODE_PRIVATE).getBoolean("muse_voice", true)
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
    private fun deskDelayLabel(seconds:Int):String = if(seconds<60) funText("${seconds}ì´ˆ","${seconds}ç§’","${seconds} sec") else funText("${seconds/60}ë¶„","${seconds/60}åˆ†","${seconds/60} min")
    private fun showDeskDelaySettings() {
        controls=MuseAlertDialogBuilder(this).setTitle(funText("ì‹œê³„ ì „í™˜ ëŒ€ê¸° ì‹œê°„","æ™‚è¨ˆã¸ã®åˆ‡æ›¿å¾…ã¡æ™‚é–“","Clock idle delay"))
            .setSingleChoiceItems(deskDelayOptions.map { deskDelayLabel(it) }.toTypedArray(),deskDelayOptions.indexOf(deskDelaySeconds)){dialog,index->
                getSharedPreferences("reading",MODE_PRIVATE).edit().putInt("desk_clock_delay_seconds",deskDelayOptions[index]).apply()
                lastInteraction=android.os.SystemClock.elapsedRealtime();dialog.dismiss();showDeskClockSettings()
            }.setNegativeButton(tr("ë‹«ê¸°"),null).create().also { d->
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
        controls = MuseAlertDialogBuilder(this).setTitle(UiText.text(this,"ì¶©ì „ ì¤‘ íƒìƒì‹œê³„","å……é›»ä¸­ã®ç½®ãæ™‚è¨ˆ","Charging desk clock"))
            .setSingleChoiceItems(arrayOf(
                UiText.text(this,"ì¼œê¸° Â· ${deskDelayLabel(deskDelaySeconds)} í›„ í‘œì‹œ","ã‚ªãƒ³ Â· ${deskDelayLabel(deskDelaySeconds)}å¾Œã«è¡¨ç¤º","On Â· after ${deskDelayLabel(deskDelaySeconds)} idle"),
                UiText.text(this,"ë„ê¸°","ã‚ªãƒ•","Off")), if(deskEnabled)0 else 1) { dialog, index ->
                getSharedPreferences("reading",MODE_PRIVATE).edit().putBoolean("desk_clock",index==0).apply()
                lastInteraction=android.os.SystemClock.elapsedRealtime();dialog.dismiss()
            }.setNeutralButton(funText("ëŒ€ê¸° ì‹œê°„","å¾…ã¡æ™‚é–“","Idle delay")){_,_->showDeskDelaySettings()}
            .setPositiveButton(UiText.text(this,"ì§€ê¸ˆ ë³´ê¸°","ä»Šã™ãè¡¨ç¤º","Show now")){_,_->
                if(charging)openDeskClock() else android.widget.Toast.makeText(this,UiText.text(this,"ì¶©ì „ê¸°ë¥¼ ì—°ê²°í•´ ì£¼ì„¸ìš”","å……é›»å™¨ã‚’æŽ¥ç¶šã—ã¦ãã ã•ã„","Connect a charger first"),android.widget.Toast.LENGTH_SHORT).show()
            }.setNegativeButton(tr("ë‹«ê¸°"),null).create().also { d->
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
    private val sensors by lazy { getSystemService(SensorManager::class.java) }
    private val shakeListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (simpleMode) {
                // Local addition: held upside down, the Muse tumbles over and the screen turns with it, as on the
                // Charm; shaking no longer clears history. Lying flat changes nothing.
                if (::screen.isInitialized && !recording) {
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
        conversationButton = button("ëŒ€í™”") { languageMode = languageMode.copy(interpreting = false); saveLanguageMode() }
        modeButton = button("í†µì—­") {
            if(funModes.mode=="practice")endFunMode()
            if (store.elevenLabs() == null) { screen.showNotice("ElevenLabs ë“±ë¡ í›„ ì‚¬ìš©í•  ìˆ˜ ìžˆìŠµë‹ˆë‹¤."); return@button }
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
            if (languageMode.input == InputLanguage.AUTO) screen.showNotice("ë°©í–¥ êµí™˜ ì „ ìž…ë ¥ ì–¸ì–´ë¥¼ ì„ íƒí•˜ì„¸ìš”.")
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
            contentDescription = UiText.text(this@MainActivity, "ì¹´ë©”ë¼ ì—´ê¸°", "ã‚«ãƒ¡ãƒ©ã‚’é–‹ã", "Open camera")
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
            contentDescription = UiText.text(this@MainActivity, "ê¸€ë¡œ ëŒ€í™”", "æ–‡å­—ã§ä¼šè©±", "Type a message")
            setPadding(0, 0, 0, 0); minimumWidth = 0; minimumHeight = 0
            elevation = 0f; stateListAnimator = null
            setOnClickListener { showComposer() }
        }
        cameraBar.addView(keyboardButton, android.widget.FrameLayout.LayoutParams(dp(48), dp(48), android.view.Gravity.START).apply { leftMargin = dp(60) })
        paintRoundButton(keyboardButton)
        settingsButton=android.widget.ImageButton(this).apply {
            setImageResource(R.drawable.ic_settings);contentDescription=funText("ì„¤ì •","è¨­å®š","Settings")
            minimumWidth=0;minimumHeight=0;setPadding(0,0,0,0);elevation=0f;stateListAnimator=null
            setOnClickListener { showSettingsMenu() }
        }
        cameraBar.addView(settingsButton,android.widget.FrameLayout.LayoutParams(dp(48),dp(48),android.view.Gravity.END).apply{rightMargin=dp(12)})
        paintRoundButton(settingsButton)
        quietMode = getSharedPreferences("reply_options", MODE_PRIVATE).getBoolean("quiet", false)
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
                android.widget.Toast.makeText(this@MainActivity, UiText.text(this@MainActivity, if (quietMode) "ì¡°ìš©í•œ ëª¨ë“œ ì¼œì§" else "ìŒì„± ë‹µë³€ ì¼œì§", if (quietMode) "ã‚µã‚¤ãƒ¬ãƒ³ãƒˆãƒ¢ãƒ¼ãƒ‰ ON" else "éŸ³å£°å¿œç­” ON", if (quietMode) "Quiet mode on" else "Voice replies on"), android.widget.Toast.LENGTH_SHORT).show()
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
            screen.onRefreshBriefing = { requestBriefing() }
            screen.onAskBriefingItem = { item -> sendTypedMessage(item.prompt(), plainConversation = true) }
            screen.onUpdateBriefingItem = { item ->
                sendTypedMessage(BriefingPrompts.askToUpdateItem(latestBriefing, item), plainConversation = true)
            }
            screen.settingsRows = {
                val ui = getSharedPreferences("gadget_ui", MODE_PRIVATE)
                listOf(
                    SettingsRow("Device", "Sound", { if (quietMode) "Off" else "On" }, icon = "sound", kind = RowKind.TOGGLE, checked = { !quietMode }) { quietButton.performClick() },
                    SettingsRow("Device", "Wi-Fi and system", icon = "wifi", kind = RowKind.NAV) { leftForCamera = true; startActivity(Intent(Settings.ACTION_SETTINGS)) },
                    SettingsRow("Device", "Bluetooth", icon = "bluetooth", kind = RowKind.NAV) { openBluetooth() },
                    SettingsRow("Device", "Music controls", { if (screen.music.allowed) "On" else "Off" }, icon = "music", kind = RowKind.TOGGLE, checked = { screen.music.allowed }) {
                        // Android only lets an app see what is playing once the owner switches this on.
                        leftForCamera = true; startActivity(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")) },
                    SettingsRow("Device", "Do Not Disturb", icon = "sound", kind = RowKind.NAV) {
                        openSystemSettings(android.provider.Settings.ACTION_SOUND_SETTINGS)
                    },
                    SettingsRow("Appearance", "Theme", { if (AvatarSync.chosenColor(this) == null) "Muse's colour" else "Custom" }, icon = "theme", kind = RowKind.NAV, swatch = { MuseTheme.accentBright(this) }) {
                        screen.showOverlay(ThemePicker(this, AvatarSync.ownColor(this), AvatarSync.chosenColor(this)) { picked ->
                            val was = AvatarSync.chosenColor(this)
                            ui.edit().apply { if (picked == null) remove("theme_colour") else putInt("theme_colour", picked) }.apply()
                            screen.hideOverlay()
                            if (picked != was) applyTheme()
                        }) },
                    SettingsRow("Appearance", "Screen timeout", { screenTimeoutLabel() }, icon = "timeout", kind = RowKind.CHOICE) {
                        val steps = intArrayOf(30, 60, 120, 300, 0); val at = steps.indexOf(ui.getInt("screen_timeout", 120))
                        ui.edit().putInt("screen_timeout", steps[(at + 1).mod(steps.size)]).apply(); stayAwake() },
                    SettingsRow("Accessibility", "Text size", icon = "sliders", kind = RowKind.NAV) { showReadingSettings() },
                    SettingsRow("Accessibility", "Color correction", icon = "theme", kind = RowKind.NAV) {
                        openSystemSettings("android.settings.COLOR_CORRECTION_SETTINGS", android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    },
                    SettingsRow("Accessibility", "Screen reader", icon = "voice", kind = RowKind.NAV) {
                        openSystemSettings(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    },
                    SettingsRow("Accessibility", "Mono audio", icon = "sound", kind = RowKind.NAV) {
                        openSystemSettings(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    },
                    SettingsRow("Side button", "Accessibility service", icon = "button", kind = RowKind.NAV) { leftForCamera = true; startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                    SettingsRow("Side button", "Single tap", { sideTapLabel() }, icon = "tap", kind = RowKind.CHOICE) { cycleSideTap() },
                    SettingsRow("Side button", "Double-tap", { sideDoubleTapLabel() }, icon = "double_tap", kind = RowKind.CHOICE) { cycleSideDoubleTap() },
                    SettingsRow("Agent", "Muse's own voice", { if (museVoice) "On" else "Off" }, icon = "voice", kind = RowKind.TOGGLE, checked = { museVoice }) {
                        ui.edit().putBoolean("muse_voice", !museVoice).apply(); connection?.voiceReplies = museVoice },
                    SettingsRow("Agent", "Reconnect to Muse", { if (connected) "Connected" else "Offline" }, icon = "link", kind = RowKind.STATUS) { disconnect(); connect() },
                    SettingsRow("Agent", "Refresh avatar", { avatarStatus }, icon = "refresh", kind = RowKind.STATUS) {
                        val link = connection
                        if (link == null || !connected) { avatarStatus = "Not connected"; screen.refreshSettings(); return@SettingsRow }
                        getSharedPreferences("avatar_sync", MODE_PRIVATE).edit().remove("revision").apply()
                        avatarStatus = "Checkingâ€¦"; screen.refreshSettings()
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
                    SettingsRow("System", "Setup check", { doctorSummary() }, icon = "check", kind = RowKind.STATUS) { showSetupDoctor() },
                    SettingsRow("System", "Pair with Muse again", icon = "pair", kind = RowKind.ACTION) { disconnect(); repairPairingRequested = true; startPairing() },
                    SettingsRow("System", "Apps", icon = "apps", kind = RowKind.NAV) { openApps() },
                    SettingsRow("System", "About", { "v" + BuildConfig.VERSION_NAME }, icon = "check", kind = RowKind.STATUS) { showAbout() },
                    SettingsRow("System", "Show all features", icon = "sliders", kind = RowKind.NAV) { ui.edit().putBoolean("simple", false).apply(); recreate() })
            }
            screen.onToggleSound = { quietButton.performClick() }
            screen.isSoundOn = { !quietMode }
        }
        setContentView(root)
        refreshLanguageControls()
        enterFullscreen()
        speech = SpeechOutput(this) { state ->
            if (sending && (state.contains("ì‹¤íŒ¨") || state in setOf("AUDIO BUSY", "AUDIO INTERRUPTED", "SPEECH FAILED", "SPEECH UNAVAILABLE"))) {
                replySpeechStopped = true
                if (continuous) stopContinuous()
            }
            if (recording || sending) return@SpeechOutput
            updateStatus(state)
            if (continuous) {
                if (state == "READY") scheduleListening()
                else if (state.contains("ì‹¤íŒ¨") || state == "AUDIO BUSY" || state == "AUDIO INTERRUPTED") stopContinuous()
            }
            if (state != "MUSE IS SPEAKING" && !recording && !sending)
                releaseScreenAwake()
        }
        speech.onReading = { text, offset -> screen.followSpeech(text, offset) }
        speech.onReadingEnd = { screen.endSpeechFollow() }
        if (BuildConfig.DEBUG) scope.launch(Dispatchers.IO) { testHookKey() }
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
        content.addView(TextView(this).apply { text = tr("í‘œì‹œ ì–¸ì–´"); textSize = 12f; setTextColor(MuseTheme.inkMuted); setPadding(12, 8, 12, 10) })
        val selected = UiText.language(this)
        for (language in DisplayLanguage.entries) {
            content.addView(TextView(this).apply {
                text = "${language.flag}  ${language.label}" + if (selected == language) "  âœ“" else ""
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
        quickButton.text = if(stopControlVisible)UiText.text(this,"â–  ìŒì„± ì •ì§€","â–  éŸ³å£°åœæ­¢","â–  Stop voice")else UiText.text(this, "ë¹ ë¥¸ ê¸°ëŠ¥", "ã‚¯ã‚¤ãƒƒã‚¯æ©Ÿèƒ½", "Quick actions")
        quickButton.contentDescription=quickButton.text
        paintButton(quickButton,stopControlVisible)
        quietButton.setImageResource(if (quietMode) R.drawable.ic_quiet else R.drawable.ic_speaker)
        quietButton.imageTintList=android.content.res.ColorStateList.valueOf(if(quietMode)MuseTheme.inkMuted else MuseTheme.onAccent(MuseTheme.accentBright(this)))
        quietButton.contentDescription = UiText.text(this, if (quietMode) "ìŒì„± OFF: ëˆŒëŸ¬ì„œ ì¼œê¸°" else "ìŒì„± ON: ëˆŒëŸ¬ì„œ ë„ê¸°", if (quietMode) "éŸ³å£° OFF: ã‚¿ãƒƒãƒ—ã—ã¦ã‚ªãƒ³" else "éŸ³å£° ON: ã‚¿ãƒƒãƒ—ã—ã¦ã‚ªãƒ•", if (quietMode) "Voice OFF: tap to enable" else "Voice ON: tap to disable")
        val circle = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(if (!quietMode) MuseTheme.accentBright(this@MainActivity) else MuseTheme.panel)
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
        // Local test hook: gated to debug builds with an explicit toggle or per-install adb-readable token.
        val hook = next.getStringExtra("r1_test") ?: return
        val enabled = getSharedPreferences("gadget_ui", MODE_PRIVATE).getBoolean("test_hooks", false)
        if (!TestHookGate.allow(BuildConfig.DEBUG, enabled, testHookKey(), next.getStringExtra("r1_hook_key"))) return
        runCatching {
            when (hook) { "work" -> { screen.setWorking(true); screen.activityNote = next.getStringExtra("text").orEmpty(); screen.postDelayed({ screen.setWorking(false); screen.activityNote = "" }, 9000) }; "lock" -> screen.postDelayed({ toggleRest() }, 1200); "music" -> screen.music.fake("River Flows in You", "Brooklyn Duo", AvatarSync.still(this)?.let { android.graphics.BitmapFactory.decodeFile(it.path) }); "musiccard" -> screen.openMusic(); "bluetooth" -> openBluetooth(); "apps" -> openApps(); "weather" -> showAnswerCard("weather", org.json.JSONObject().put("condition", next.getStringExtra("text") ?: "Cloudy").put("temperature", 42).put("location", "Sample City").put("rain_percent", 2).put("wind", "NW 4 mph").put("night", next.getIntExtra("n", 0) == 1), "t" + System.currentTimeMillis()); "score" -> showAnswerCard("score", org.json.JSONObject().put("league", "NBA").put("status", "Final").put("away_team", "BOS").put("away_score", 105).put("home_team", "CHA").put("home_score", 99), "t" + System.currentTimeMillis()); "briefing" -> showAnswerCard("card", org.json.JSONObject().put("label", "TONIGHT").put("title", "Christmas parade").put("body", "Starts at 7 on Main Street. Roads close from 6. Park at the school lot."), "t" + System.currentTimeMillis()); "timer" -> { android.util.Log.i("MuseR1", "timer test: exact=" + LocalClock.exact(this)); if (LocalClock.exact(this)) { LocalClock.add(this, ClockCommand("timer", seconds = next.getIntExtra("n", 8).toLong(), title = "Test")); watchClock() } }; "alarm" -> screen.showOverlay(AlarmCard(this, { screen.hideOverlay() }, { screen.hideOverlay() }).apply { title = "Alarm 1"; time = "04:47" }); "theme" -> screen.showOverlay(ThemePicker(this, AvatarSync.ownColor(this), AvatarSync.chosenColor(this)) { screen.hideOverlay() }); "tumble" -> screen.tumble(); "celebrate" -> screen.celebrate(); "wake" -> screen.wake(); "tray" -> screen.openTray(); "options" -> screen.showOptions(listOf("Mar 12-16, 4 nights", "Mar 12-17, 5 nights", "Let it lapse")) { index -> android.util.Log.i("MuseR1", "test option picked $index") }; "rest" -> screen.postDelayed({ toggleRest() }, 1500); "pill" -> screen.flashPill("Device hot", 6000); "shape" -> connection?.let { c -> scope.launch(Dispatchers.IO) { runCatching { c.debugShape(next.getIntExtra("n", 10)) }.onFailure { android.util.Log.i("MuseR1", "shape failed " + it) } } }; "cards" -> connection?.let { c -> scope.launch(Dispatchers.IO) { runCatching { c.replayCards(next.getIntExtra("n", 60)) }.onFailure { android.util.Log.i("MuseR1", "cards failed " + it) } } }; "pics" -> connection?.let { c -> scope.launch { val paths = runCatching { withContext(Dispatchers.IO) { c.recentImagePaths() } }.getOrDefault(emptyList()); android.util.Log.i("MuseR1", "pics: " + paths.size); if (paths.isNotEmpty()) receiveImages("test-" + System.currentTimeMillis(), paths) } }; "outside" -> next.getStringExtra("text")?.let { receiveOutside("test-" + System.currentTimeMillis(), it, OutsideRouting.Candidate(deviceOrigin = OutsideRouting.DeviceOrigin.OURS)) }; "say" -> next.getStringExtra("text")?.let { sendTypedMessage(it, plainConversation = true) }; "news" -> receiveOutside("test-" + System.currentTimeMillis(), "Flight to Rome just got cheaper. Ready to book?", OutsideRouting.Candidate(deviceOrigin = OutsideRouting.DeviceOrigin.OURS)) }
        }.onFailure { android.util.Log.w("MuseR1", "test hook ignored: " + it.javaClass.simpleName) }
    }
    internal val replyMuted get() = quietMode
    internal fun toggleReplyMute() {
        quietMode = !quietMode
        getSharedPreferences("reply_options", MODE_PRIVATE).edit().putBoolean("quiet", quietMode).apply()
        if (quietMode) {
            speech.stop()
            if (continuous && !sending && !recording) scheduleListening()
        }
        refreshQuickControls()
    }



    private fun showQuickQuestions() {
        if (recording || sending || quickDialog != null || composer != null) return
        stopContinuous(); speech.stop()
        val labels = arrayOf(
            UiText.text(this, "ì‚¬ì§„ ì† ê¸€ìž ë²ˆì—­", "å†™çœŸã®æ–‡å­—ã‚’ç¿»è¨³", "Translate photo text"),
            UiText.text(this, "ì‚¬ì§„ìœ¼ë¡œ ë¬¼ì–´ë³´ê¸°", "å†™çœŸã§è³ªå•", "Ask about a photo"),
            UiText.text(this, "ëŒ€í™” ìš”ì•½", "ä¼šè©±ã‚’è¦ç´„", "Summarize conversation"),
            UiText.text(this, "ì‰½ê²Œ ì„¤ëª…í•´ ì¤˜", "ã‚ã‹ã‚Šã‚„ã™ãèª¬æ˜Ž", "Explain simply"),
            UiText.text(this, "ì¦ê²¨ì°¾ê¸°", "ãŠæ°—ã«å…¥ã‚Š", "Favorites"),
            UiText.text(this, "ëŒ€í™” ê²€ìƒ‰", "ä¼šè©±æ¤œç´¢", "Search conversations"),
            UiText.text(this, "ìŒì„± ë©”ëª¨", "éŸ³å£°ãƒ¡ãƒ¢", "Voice memos"),
            UiText.text(this, "ì´ì „ ì‚¬ì§„ì— ì´ì–´ ì§ˆë¬¸", "å‰ã®å†™çœŸã«ç¶šã‘ã¦è³ªå•", "Follow up on photo"),
            UiText.text(this, "ê¸€ìž í¬ê¸°Â·ìŒì„± ì†ë„", "æ–‡å­—ã‚µã‚¤ã‚ºãƒ»éŸ³å£°é€Ÿåº¦", "Text size & voice speed"),
            UiText.text(this,"ì•ŒëžŒÂ·íƒ€ì´ë¨¸","ã‚¢ãƒ©ãƒ¼ãƒ ãƒ»ã‚¿ã‚¤ãƒžãƒ¼","Alarms & timers"),
            UiText.text(this,"í™”ë©´ ìžë™ êº¼ì§","ç”»é¢ã®è‡ªå‹•æ¶ˆç¯","Screen timeout"),
            UiText.text(this,"ì¼ì •Â·ì•½ì† ë¦¬ë§ˆì¸ë”","äºˆå®šãƒªãƒžã‚¤ãƒ³ãƒ€ãƒ¼","Appointment reminders"),
            UiText.text(this,"ì¶©ì „ ì¤‘ íƒìƒì‹œê³„","å……é›»ä¸­ã®ç½®ãæ™‚è¨ˆ","Charging desk clock"),
            funText("ë°˜ì‘í•˜ëŠ” ì•„ë°”íƒ€","ã‚¢ãƒã‚¿ãƒ¼ã®å‹•ã","Reactive avatar"),funText("ì¹´ë©”ë¼ ë³´ë¬¼ì°¾ê¸°","ã‚«ãƒ¡ãƒ©å®æŽ¢ã—","Camera treasure hunt"),funText("í•œÂ·ì¼Â·ì˜ íšŒí™” íŒŒíŠ¸ë„ˆ","éŸ“ãƒ»æ—¥ãƒ»è‹± ä¼šè©±ãƒ‘ãƒ¼ãƒˆãƒŠãƒ¼","Conversation partner"))
        // Display order is separate from action IDs so reordered rows retain their behavior.
        val actionOrder = listOf(
            9, 11, 6,       // Daily tools: alarms, reminders, voice memos.
            0, 1, 7,        // Photo translation, questions, follow-up.
            2, 3, 4, 5,     // Conversation helpers and saved history.
            15, 14          // Practice and play. Preferences live in Settings.
        )
        val orderedLabels = actionOrder.map { labels[it] }.toTypedArray()
        quickDialog = MuseAlertDialogBuilder(this).setTitle(UiText.text(this, "ë¹ ë¥¸ ê¸°ëŠ¥", "ã‚¯ã‚¤ãƒƒã‚¯æ©Ÿèƒ½", "Quick actions"))
            .setItems(orderedLabels) { _, position ->
                val which = actionOrder[position]
                when (which) {
                    7 -> {
                        val photo = PhotoQuestion.last
                        if (photo == null) screen.showNotice(UiText.text(this, "ë¨¼ì € ì‚¬ì§„ì„ ì°ì–´ Museì— ë³´ë‚´ ì£¼ì„¸ìš”. ì•±ì´ ì¢…ë£Œë˜ë©´ ì‚¬ì§„ì€ ê¸°ì–µí•˜ì§€ ì•ŠìŠµë‹ˆë‹¤.", "å…ˆã«å†™çœŸã‚’Museã«é€ã£ã¦ãã ã•ã„ã€‚ã‚¢ãƒ—ãƒªçµ‚äº†å¾Œã¯å†™çœŸã‚’ä¿æŒã—ã¾ã›ã‚“ã€‚", "Send a photo first. Photos are not retained after the app process ends."))
                        else controls = MuseAlertDialogBuilder(this).setTitle(UiText.text(this, "ì´ì „ ì‚¬ì§„", "å‰ã®å†™çœŸ", "Previous photo"))
                            .setItems(arrayOf(UiText.text(this, "ê°™ì€ ì‚¬ì§„ìœ¼ë¡œ ì§ˆë¬¸", "åŒã˜å†™çœŸã§è³ªå•", "Ask with same photo"), UiText.text(this, "ì‚¬ì§„ ê¸°ì–µ ì§€ìš°ê¸°", "å†™çœŸã‚’å¿˜ã‚Œã‚‹", "Forget photo"))) { _, choice ->
                                if (choice == 0) showComposer("", true, photo) else PhotoQuestion.last = null
                            }.show()
                    }
                    8 -> showReadingSettings()
                    9 -> showClockPanel()
                    10 -> showScreenTimeoutSettings()
                    11 -> showClockPanel(ClockCommand("reminder"))
                    12 -> showDeskClockSettings()
                    13 -> controls=MuseAlertDialogBuilder(this).setTitle(funText("ë°˜ì‘í•˜ëŠ” ì•„ë°”íƒ€","ã‚¢ãƒã‚¿ãƒ¼ã®å‹•ã","Reactive avatar"))
                        .setSingleChoiceItems(arrayOf(funText("ì¼œê¸°","ã‚ªãƒ³","On"),funText("ë„ê¸°","ã‚ªãƒ•","Off")),if(getSharedPreferences("gadget_ui",MODE_PRIVATE).getBoolean("reactive_avatar",true))0 else 1){d,index->getSharedPreferences("gadget_ui",MODE_PRIVATE).edit().putBoolean("reactive_avatar",index==0).apply();screen.invalidateAvatar();d.dismiss()}.show()
                    14 -> showHunt()
                    15 -> choosePractice()
                    4, 5, 6 -> startActivity(Intent(this, LibraryActivity::class.java).putExtra("mode", when(which) { 4 -> 1; 6 -> 2; else -> 0 }))
                    0, 1 -> startActivity(Intent(this, CameraActivity::class.java).putExtra("translate_photo", which == 0))
                    2 -> showComposer(UiText.text(this, "ì§€ê¸ˆê¹Œì§€ ëŒ€í™”ì˜ í•µì‹¬ì„ í•œêµ­ì–´ë¡œ ì§§ê²Œ ìš”ì•½í•´ ì¤˜.", "ã“ã‚Œã¾ã§ã®ä¼šè©±ã®è¦ç‚¹ã‚’æ—¥æœ¬èªžã§çŸ­ãã¾ã¨ã‚ã¦ã€‚", "Briefly summarize the key points of our conversation in English."), true)
                    3 -> showComposer(UiText.text(this, "ë°©ê¸ˆ ë‹µë³€ì„ ì‰¬ìš´ ë§ê³¼ ì˜ˆì‹œë¡œ í•œêµ­ì–´ë¡œ ì„¤ëª…í•´ ì¤˜.", "ç›´å‰ã®å›žç­”ã‚’ã‚„ã•ã—ã„æ—¥æœ¬èªžã¨ä¾‹ã§èª¬æ˜Žã—ã¦ã€‚", "Explain your last answer in simple English with an example."), true)
                }
            }.setNegativeButton(tr("ë‹«ê¸°"), null).create().also { dialog ->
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
        if(BuildConfig.DEMO)return "Offline demo Â· Sample Wi-Fi"
        val wifi=getSystemService(android.net.wifi.WifiManager::class.java)
        if(!wifi.isWifiEnabled)return funText("êº¼ì§ Â· ëˆŒëŸ¬ ì—°ê²°","ã‚ªãƒ• Â· ã‚¿ãƒƒãƒ—ã—ã¦æŽ¥ç¶š","Off Â· Tap to connect")
        val cm=getSystemService(android.net.ConnectivityManager::class.java)
        val caps=cm.allNetworks.mapNotNull { cm.getNetworkCapabilities(it) }
            .firstOrNull { it.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) && it.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) }
        return when {
            caps==null->funText("ì—°ê²°ë˜ì§€ ì•ŠìŒ Â· ë„¤íŠ¸ì›Œí¬ ì„ íƒ","æœªæŽ¥ç¶š Â· ãƒãƒƒãƒˆãƒ¯ãƒ¼ã‚¯ã‚’é¸æŠž","Not connected Â· Choose a network")
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)->funText("ì—°ê²°ë¨ Â· ì¸í„°ë„· ì‚¬ìš© ê°€ëŠ¥","æŽ¥ç¶šæ¸ˆã¿ Â· ã‚¤ãƒ³ã‚¿ãƒ¼ãƒãƒƒãƒˆåˆ©ç”¨å¯","Connected Â· Internet available")
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)->funText("Wi-Fi ì—°ê²°ë¨ Â· ë¡œê·¸ì¸ í•„ìš”","Wi-FiæŽ¥ç¶šæ¸ˆã¿ Â· ãƒ­ã‚°ã‚¤ãƒ³ãŒå¿…è¦","Wi-Fi connected Â· Sign-in needed")
            else->funText("Wi-Fi ì—°ê²°ë¨ Â· ì¸í„°ë„· ë¯¸í™•ì¸","Wi-FiæŽ¥ç¶šæ¸ˆã¿ Â· ã‚¤ãƒ³ã‚¿ãƒ¼ãƒãƒƒãƒˆæœªç¢ºèª","Wi-Fi connected Â· Internet unconfirmed")
        }
    }
    private fun showSettingsMenu() {
        if(recording || sending || composer!=null || settingsDialog?.isShowing==true)return
        stopContinuous(false);speech.stop();closeDeskClock()
        val connection=funText("ì—°ê²°","æŽ¥ç¶š","Connection")
        val appearance=funText("í™”ë©´Â·ì†Œë¦¬","ç”»é¢ãƒ»ã‚µã‚¦ãƒ³ãƒ‰","Display & sound")
        fun entry(id:String,title:String,subtitle:String,section:String=appearance,action:()->Unit)=MuseSettingsDialog.Entry(id,title,subtitle,section,action)
        val entries=listOf(
            entry("wifi","Wi-Fi","",connection){openWifiPanel()},
            entry("reading",funText("ê¸€ìž í¬ê¸°Â·ìŒì„± ì†ë„","æ–‡å­—ã‚µã‚¤ã‚ºãƒ»éŸ³å£°é€Ÿåº¦","Text size & voice speed"),funText("íŽ¸í•˜ê²Œ ì½ê³  ë“£ê¸°","èª­ã¿ã‚„ã™ã•ãƒ»èžãã‚„ã™ã•","Reading and speech preferences")){showReadingSettings()},
            entry("waiting_voice",funText("ëŒ€ê¸° ìŒì„±","å¾…æ©ŸéŸ³å£°","Waiting voice"),funText("ì‘ë‹µì„ ê¸°ë‹¤ë¦´ ë•Œ ì§§ê²Œ ì•ˆë‚´","å¿œç­”ã‚’å¾…ã¤é–“ã«çŸ­ãã”æ¡ˆå†…","Short cue while waiting")){showWaitingVoiceSettings()},
            entry("volume",funText("ìŒëŸ‰","éŸ³é‡","Volume"),funText("ìŒì„± ë‹µë³€Â·ë°°ê²½ìŒ í¬ê¸°","éŸ³å£°å¿œç­”ãƒ»BGMã®éŸ³é‡","Voice and music volume")){showVolumeSettings()},
            entry("brightness",funText("í™”ë©´ ë°ê¸°","ç”»é¢ã®æ˜Žã‚‹ã•","Screen brightness"),funText("ì‹œìŠ¤í…œ ë˜ëŠ” 20â€“100% ì„ íƒ","ã‚·ã‚¹ãƒ†ãƒ ã¾ãŸã¯20â€“100%","System or 20â€“100%")){showBrightnessSettings()},
            entry("screen",funText("í™”ë©´ ìžë™ êº¼ì§","ç”»é¢ã®è‡ªå‹•æ¶ˆç¯","Screen timeout"),funText("Muse í™”ë©´ ê³„ì† ì¼œê¸° ì„ íƒ","Museç”»é¢ã®å¸¸æ™‚ç‚¹ç¯","Choose whether Muse stays awake")){showScreenTimeoutSettings()},
            entry("clock",funText("ì¶©ì „ ì¤‘ íƒìƒì‹œê³„","å……é›»ä¸­ã®ç½®ãæ™‚è¨ˆ","Charging desk clock"),funText("ì‹œê³„ í‘œì‹œÂ·ì „í™˜ ëŒ€ê¸° ì‹œê°„","æ™‚è¨ˆè¡¨ç¤ºãƒ»åˆ‡æ›¿å¾…ã¡æ™‚é–“","Clock display and idle delay")){showDeskClockSettings()},
            entry("avatar",funText("ë°˜ì‘í•˜ëŠ” ì•„ë°”íƒ€","ã‚¢ãƒã‚¿ãƒ¼ã®å‹•ã","Reactive avatar"),funText("ëŒ€í™” ì¤‘ ì•„ë°”íƒ€ ì›€ì§ìž„","ä¼šè©±ä¸­ã®ã‚¢ãƒã‚¿ãƒ¼ã®å‹•ã","Avatar animation during conversation")){showAvatarSettings()},
            entry("language",funText("í‘œì‹œ ì–¸ì–´","è¡¨ç¤ºè¨€èªž","Display language"),"í•œêµ­ì–´ Â· æ—¥æœ¬èªž Â· English"){showSettingsLanguage()},
            entry("power",funText("ì „ì› ë„ê¸°","é›»æºã‚’åˆ‡ã‚‹","Power off"),funText("Android ì „ì› ë©”ë‰´ ì—´ê¸°","Androidã®é›»æºãƒ¡ãƒ‹ãƒ¥ãƒ¼ã‚’é–‹ã","Open Android's power menu"),funText("ê¸°ê¸°","ç«¯æœ«","Device")){requestPowerMenu()}
        )
        settingsDialog=MuseSettingsDialog(this,entries,::wifiSettingsSummary){
            if(connected)funText("Muse ì—°ê²°ë¨ Â· ì‚¬ì´ë“œ ë²„íŠ¼Â·ì‹œìŠ¤í…œ","MuseæŽ¥ç¶šæ¸ˆã¿ Â· ãƒœã‚¿ãƒ³ãƒ»ã‚·ã‚¹ãƒ†ãƒ ","Muse connected Â· Buttons and system")
            else funText("Muse ì—°ê²° ì•ˆ ë¨ Â· íŽ˜ì–´ë§Â·ì‚¬ì´ë“œ ë²„íŠ¼","MuseæœªæŽ¥ç¶š Â· ãƒšã‚¢ãƒªãƒ³ã‚°ãƒ»ãƒœã‚¿ãƒ³","Muse offline Â· Pairing and side button")
        }.also { d-> d.setOnDismissListener{settingsDialog=null;lastInteraction=android.os.SystemClock.elapsedRealtime()};d.show() }
    }
    private fun requestPowerMenu(confirmed: Boolean = false) {
        val service = SideButtonService.powerMenuService(this)
        fun notice(text: String) = android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_LONG).show()
        when (PowerMenuRequest.decide(recording, sending, service != null, confirmed)) {
            PowerMenuRequest.Action.IGNORE -> Unit
            PowerMenuRequest.Action.SERVICE_REQUIRED -> notice(funText(
                "ì˜† ë²„íŠ¼ ì œì–´ë¥¼ ì¼œì•¼ ì‚¬ìš©í•  ìˆ˜ ìžˆì–´ìš”", "ã‚µã‚¤ãƒ‰ãƒœã‚¿ãƒ³æ“ä½œã‚’æœ‰åŠ¹ã«ã—ã¦ãã ã•ã„", "Enable Side button controls to use this"))
            PowerMenuRequest.Action.CONFIRM -> {
                if (controls?.isShowing == true) return
                controls = MuseAlertDialogBuilder(this)
                    .setTitle(funText("ì „ì› ë©”ë‰´ë¥¼ ì—´ê¹Œìš”?", "é›»æºãƒ¡ãƒ‹ãƒ¥ãƒ¼ã‚’é–‹ãã¾ã™ã‹ï¼Ÿ", "Open the power menu?"))
                    .setMessage(funText("ì‹œìŠ¤í…œ ë©”ë‰´ì—ì„œ ì „ì› ë„ê¸°ë¥¼ ì„ íƒí•˜ì„¸ìš”.", "ã‚·ã‚¹ãƒ†ãƒ ãƒ¡ãƒ‹ãƒ¥ãƒ¼ã§ã€Œé›»æºã‚’åˆ‡ã‚‹ã€ã‚’é¸ã‚“ã§ãã ã•ã„ã€‚", "Choose Power off in the system menu."))
                    .setNegativeButton(tr("Cancel"), null)
                    .setPositiveButton(funText("ì—´ê¸°", "é–‹ã", "Open")) { _, _ -> requestPowerMenu(confirmed = true) }
                    .show()
            }
            PowerMenuRequest.Action.OPEN_POWER_MENU -> if (service?.openPowerMenu() != true) notice(funText(
                "ì „ì› ë©”ë‰´ë¥¼ ì—´ì§€ ëª»í–ˆì–´ìš”. ë‹¤ì‹œ ì‹œë„í•´ ì£¼ì„¸ìš”.", "é›»æºãƒ¡ãƒ‹ãƒ¥ãƒ¼ã‚’é–‹ã‘ã¾ã›ã‚“ã§ã—ãŸã€‚ã‚‚ã†ä¸€åº¦ãŠè©¦ã—ãã ã•ã„ã€‚", "Couldn't open the power menu. Try again."))
        }
    }
    private fun showWaitingVoiceSettings() {
        controls = MuseAlertDialogBuilder(this).setTitle(funText("ëŒ€ê¸° ìŒì„±", "å¾…æ©ŸéŸ³å£°", "Waiting voice"))
            .setSingleChoiceItems(arrayOf(funText("ì¼œê¸°", "ã‚ªãƒ³", "On"), funText("ë„ê¸°", "ã‚ªãƒ•", "Off")), if (waitingVoiceEnabled) 0 else 1) { dialog, index ->
                getSharedPreferences("reply_options", MODE_PRIVATE).edit().putBoolean("waiting_voice", index == 0).apply()
                if (index != 0) speech.cancelWarmup()
                dialog.dismiss()
            }.setNegativeButton(tr("ë‹«ê¸°"), null).show()
    }

    private fun openWifiPanel() {
        if(BuildConfig.DEMO)return
        // Password entry stays in Android's trusted Wi-Fi dialog; Muse never receives it.
        returnToSettings=true
        try { startActivity(Intent(Settings.Panel.ACTION_WIFI)) }
        catch(_:android.content.ActivityNotFoundException) {
            try { startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
            catch(_:android.content.ActivityNotFoundException) { returnToSettings=false;android.widget.Toast.makeText(this,funText("Wi-Fi ì„¤ì •ì„ ì—´ ìˆ˜ ì—†ìŠµë‹ˆë‹¤","Wi-Fiè¨­å®šã‚’é–‹ã‘ã¾ã›ã‚“","Wi-Fi settings unavailable"),android.widget.Toast.LENGTH_SHORT).show() }
        }
    }
    private fun showAvatarSettings() {
        controls=MuseAlertDialogBuilder(this).setTitle(funText("ë°˜ì‘í•˜ëŠ” ì•„ë°”íƒ€","ã‚¢ãƒã‚¿ãƒ¼ã®å‹•ã","Reactive avatar"))
            .setSingleChoiceItems(arrayOf(funText("ì¼œê¸°","ã‚ªãƒ³","On"),funText("ë„ê¸°","ã‚ªãƒ•","Off")),if(getSharedPreferences("gadget_ui",MODE_PRIVATE).getBoolean("reactive_avatar",true))0 else 1){d,index->
                getSharedPreferences("gadget_ui",MODE_PRIVATE).edit().putBoolean("reactive_avatar",index==0).apply();screen.invalidateAvatar();d.dismiss()
            }.setNegativeButton(tr("ë‹«ê¸°"),null).show()
    }
    private fun showBrightnessSettings() {
        controls=BrightnessDialog(this).also {it.show()}
    }
    private fun showSettingsLanguage() {
        controls=MuseAlertDialogBuilder(this).setTitle(funText("í‘œì‹œ ì–¸ì–´","è¡¨ç¤ºè¨€èªž","Display language"))
            .setSingleChoiceItems(DisplayLanguage.entries.map{"${it.flag} ${it.label}"}.toTypedArray(),UiText.language(this).ordinal){d,index->
                UiText.set(this,DisplayLanguage.entries[index]);refreshLanguageControls();screen.refreshDisplayLanguage();if(hasConversation)renderConversation()
                d.dismiss();settingsDialog?.dismiss();showSettingsMenu()
            }.setNegativeButton(tr("ë‹«ê¸°"),null).show()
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
        controls=MuseAlertDialogBuilder(this).setTitle(funText("ìŒëŸ‰","éŸ³é‡","Volume")).setView(content).setNegativeButton(tr("ë‹«ê¸°"),null).show()
    }

    private fun showScreenTimeoutSettings() {
        controls = MuseAlertDialogBuilder(this)
            .setTitle(UiText.text(this, "í™”ë©´ ìžë™ êº¼ì§", "ç”»é¢ã®è‡ªå‹•æ¶ˆç¯", "Screen timeout"))
            .setSingleChoiceItems(arrayOf(
                UiText.text(this, "ì¼œê¸° Â· ì¼ì • ì‹œê°„ í›„ êº¼ì§", "ã‚ªãƒ³ Â· ä¸€å®šæ™‚é–“ã§æ¶ˆç¯", "On Â· turn off after inactivity"),
                UiText.text(this, "ë„ê¸° Â· Muse í™”ë©´ ê³„ì† ì¼œê¸°", "ã‚ªãƒ• Â· Museç”»é¢ã‚’ç‚¹ç¯ã—ãŸã¾ã¾", "Off Â· keep Muse screen on")
            ), if (keepScreenAwake) 1 else 0) { dialog, choice ->
                getSharedPreferences("reading", MODE_PRIVATE).edit().putBoolean("keep_screen_awake", choice == 1).apply()
                releaseScreenAwake()
                dialog.dismiss()
            }
            .setNegativeButton(tr("ë‹«ê¸°"), null).show()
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
                "Android " + android.os.Build.VERSION.RELEASE + " Â· " + android.os.Build.MODEL + "\n\n" +
                "Not affiliated with Meta or Rabbit.\nUpdates: run scripts/install.sh again.")
            .setPositiveButton("OK", null).show()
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
        val titles = arrayOf("Talk to Muse", "Screens", "Little things")
        val bodies = arrayOf(
            "Hold the side button and speak. Release to send.\nTap the side button to lock; tap again to wake.",
            "Swipe up for camera, notes, chat, games and settings.\nSwipe down for the conversation.\nSwipe left for Today's Briefing.",
            "Turn the R1 over and the Muse tumbles.\nPlug in a charger and it celebrates.\nHold the side button and turn the wheel for volume.")
        if (step !in titles.indices) return
        val builder = MuseAlertDialogBuilder(this).setTitle(titles[step]).setMessage(bodies[step])
        builder.setPositiveButton(if (step == titles.lastIndex) "Done" else "Next") { _, _ ->
            if (step < titles.lastIndex) walkthroughStep(step + 1)
        }
        builder.setNegativeButton("Skip", null)
        controls = builder.show()
    }

    private fun showReadingSettings() {
        controls = MuseAlertDialogBuilder(this).setTitle(UiText.text(this, "ì½ê¸°Â·ìŒì„± ì„¤ì •", "æ–‡å­—ãƒ»éŸ³å£°è¨­å®š", "Reading & voice"))
            .setItems(arrayOf(UiText.text(this, "ê¸€ìž í¬ê¸°", "æ–‡å­—ã‚µã‚¤ã‚º", "Text size"), UiText.text(this, "ìŒì„± ì†ë„", "éŸ³å£°é€Ÿåº¦", "Voice speed"))) { _, choice ->
                val values = if(choice == 0) ReadingSettings.sizes else ReadingSettings.speeds
                val current = if(choice == 0) ReadingSettings.size(this) else ReadingSettings.speed(this)
                val labels = values.map { if(choice == 0) "${it.toInt()} sp" else "${it}Ã—" }.toTypedArray()
                controls = MuseAlertDialogBuilder(this).setTitle(if(choice == 0) UiText.text(this,"ê¸€ìž í¬ê¸°","æ–‡å­—ã‚µã‚¤ã‚º","Text size") else UiText.text(this,"ìŒì„± ì†ë„","éŸ³å£°é€Ÿåº¦","Voice speed"))
                    .setSingleChoiceItems(labels, values.indexOfFirst { it == current }) { d, index ->
                        getSharedPreferences("reading", MODE_PRIVATE).edit().putFloat(if(choice == 0) "size" else "speed", values[index]).apply()
                        if(choice == 0) { screen.refreshTextSize(); if(hasConversation) renderConversation() }
                        else speech.stop()
                        d.dismiss()
                    }.setNegativeButton(tr("ë‹«ê¸°"),null).show()
            }.setNegativeButton(tr("ë‹«ê¸°"),null).show()
    }

    private fun refreshLanguageControls() {
        refreshBatteryStatus()
        refreshFunStatus()
        refreshQuickControls()
        conversationButton.text = tr("ëŒ€í™”"); modeButton.text = tr("í†µì—­")
        settingsButton.contentDescription=funText("ì„¤ì •","è¨­å®š","Settings")
        displayLanguageButton.text = "${UiText.language(this).flag} âŒ„"
        displayLanguageButton.contentDescription = tr("í‘œì‹œ ì–¸ì–´")
        displayLanguageButton.isEnabled = !recording && !sending && !continuous
        paintButton(displayLanguageButton, false)
        languageRow.visibility = if (languageMode.interpreting) View.VISIBLE else View.GONE
        inputButton.text = "${tr(languageMode.input.label)} âŒ„"
        inputButton.contentDescription = "ìž…ë ¥ ì–¸ì–´: ${languageMode.input.label}"
        targetButton.text = "${tr(languageMode.target.label)} âŒ„"
        targetButton.contentDescription = "ë²ˆì—­ ì–¸ì–´: ${languageMode.target.label}"
        targetButton.visibility = if (languageMode.interpreting) View.VISIBLE else View.GONE
        swapButton.visibility = targetButton.visibility
        listOf(conversationButton, modeButton, inputButton, targetButton, swapButton).forEach { it.isEnabled = !recording && !sending && !continuous }
        continuousButton.visibility = if (languageMode.interpreting) View.VISIBLE else View.INVISIBLE
        continuousButton.isEnabled = continuous || (!recording && !sending)
        continuousButton.text = if (continuous) { if (recording) "â— ë“£ëŠ” ì¤‘ Â· ì¤‘ì§€" else "â–  ì¤‘ì§€" } else "â–¶ ì—°ì† í†µì—­"
        continuousButton.text = tr(continuousButton.text.toString())
        continuousButton.contentDescription = if (continuous) "ì—°ì† í†µì—­ ì¤‘ì§€" else "ì—°ì† í†µì—­ ì‹œìž‘"
        continuousButton.contentDescription = tr(continuousButton.contentDescription.toString())
        swapButton.text = "â‡„"
        swapButton.contentDescription = "ìž…ë ¥ ì–¸ì–´ì™€ ë²ˆì—­ ì–¸ì–´ êµí™˜"
        paintButton(conversationButton, !languageMode.interpreting)
        paintButton(modeButton, languageMode.interpreting)
        paintButton(inputButton, false); paintButton(targetButton, false); paintButton(swapButton, false)
        paintButton(continuousButton, continuous)
    }

    private fun startContinuous() {
        if (!languageMode.interpreting || recording || sending || !historyLoaded) return
        if (!connected || store.elevenLabs() == null) { screen.showNotice("Museì™€ ElevenLabs ì—°ê²°ì„ í™•ì¸í•˜ì„¸ìš”."); return }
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
        endBriefingRequest("Briefing interrupted. Tap refresh to try again.")
        releaseScreenAwake()
        if (pending) { disconnect(); if (reconnect && foreground === this) connect() }
        updateStatus("ì—°ì† í†µì—­ ì¤‘ì§€")
    }

    private fun saveLanguageMode() {
        languagePreferences.edit().putBoolean("interpreting", languageMode.interpreting)
            .putString("input", languageMode.input.name).putString("target", languageMode.target.name).apply()
        refreshLanguageControls()
    }

    private fun chooseLanguage(target: Boolean) {
        if (store.elevenLabs() == null) { screen.showNotice("ElevenLabs ë“±ë¡ì´ í•„ìš”í•©ë‹ˆë‹¤."); return }
        val languages = InputLanguage.entries.filter { !target || it != InputLanguage.AUTO }
        languageDialog = MuseAlertDialogBuilder(this).setTitle(tr(if (target) "ë²ˆì—­í•  ì–¸ì–´" else "ë§í•˜ëŠ” ì–¸ì–´"))
            .setItems(languages.map { tr(it.label) }.toTypedArray()) { _, which ->
                languageMode = if (target) languageMode.copy(target = languages[which]) else languageMode.copy(input = languages[which])
                saveLanguageMode()
            }.setNegativeButton(tr("ë‹«ê¸°"), null).show()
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
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) {
                // A corrupt file must not wedge every input path: set it aside and start fresh.
                if (historyStore.quarantine()) {
                    historyLoaded = true
                    updateStatus("HISTORY RESET")
                    screen.showNotice("Display history was corrupted and set aside.\n\nA fresh history starts now.")
                    screen.setHistoryState(false, true)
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
            .setMessage(tr("This clears only this r1's display history. Your conversation remains in Meta Muse, and Muse still remembers earlier turns."))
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
                funText("Muse ë‹¤ì‹œ íŽ˜ì–´ë§", "Museã¨å†ãƒšã‚¢ãƒªãƒ³ã‚°", "Pair with Muse again"),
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
        val link = connection
        scope.launch {
            val mp3 = if (link == null) null else withContext(Dispatchers.IO) { runCatching { link.voiceMp3(id) }.getOrNull() }
            if (replySpeechStopped || recording) return@launch
            if (mp3 != null && mp3.size > 200) {
                val file = withContext(Dispatchers.IO) {
                    cacheDir.listFiles { f -> f.name.startsWith("muse-voice-") }?.forEach { it.delete() }
                    java.io.File(cacheDir, "muse-voice-${System.currentTimeMillis()}.mp3").also { it.writeBytes(mp3) }
                }
                speech.playFile(file)
            } else speech.speak(text, replyLanguage())
        }
    }

    /**
     * Local addition: a Muse message this gadget did not ask for. Proactive messages are shown and spoken,
     * and so are answers threaded to this gadget's own turns; answers to messages typed on the phone or the
     * web stay silent â€” they are shown in the conversation only.
     */
    private var connectedAt = 0L
    private var lastOwnSendAt = 0L // the three turn-sends mark this
    private var lastForeignUserAt = 0L // a user question arrived that this gadget did not send
    private var lastForeignUserSeq = 0L // its chat sequence: the latest question before an answer helps fallback ordering
    private var lastOwnUserSeq = 0L // our own question's chat sequence, once its echo is seen on the stream
    private val ownUserTurnIds = LinkedHashSet<String>() // acknowledged / own-device user IDs kept across reconnects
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
        // Ownership is checked from protocol provenance (chat_context.device_id, reply_to_message_id,
        // metadata.proactive_reply_to_message_id, and metadata.root_message_execution_id).
        val resolved = candidate.copy(
            ownTurn = candidate.ownTurn || (candidate.parent.isNotBlank() && (candidate.parent in ownUserTurnIds || connection?.isOwnTurnMessage(candidate.parent) == true)),
            ownProactiveParent = candidate.ownProactiveParent || (candidate.proactiveParent.isNotBlank() && candidate.proactiveParent in ownUserTurnIds),
        )
        val proactive = resolved.parent.isBlank()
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
        wakeScreen()
        if (sending && activeTurn != null && speak) {
            // A turn is open and Muse has answered in a message of its own (it often says "give me a
            // sec", looks something up, then answers separately). That is the reply: finish the turn with it.
            // Foreign answers never finish one of our turns; they stay silent history below.
            receiveReply(id, text, true)
            return
        }
        stayAwake()
        val turn = ConversationTurn()
        turn.replies[id] = text
        history.add(turn); historyStore.save(history)
        if (proactive) screen.nextTag = "NEW FROM MUSE"; MuseTheme.haptic(screen, MuseTheme.Haptic.WARN)
        renderConversation()
        if (simpleMode && text.length > LONG_ANSWER) screen.post { screen.openAnswer() }
        if (museVoice && !quietMode) { replySpeechStopped = false; museVoiceSpoken.add(id); speakInMuseVoice(id, text) }
    }

    // Local addition: what the web chat shows besides text: what Muse is doing, its browser tasks, result cards.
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

    // Local addition: the gadget-app service. One running app, the app.*/files.* commands, the launcher.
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
            // sys_keep_awake: hold the screen while an app wants it, up to a sane ceiling.
            if (on) stayAwake() else releaseScreenAwake()
        }

        override fun brightness(percent: Int) {
            if (percent in 1..100) setBrightness(percent / 100f)
            else setBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
        }

        override fun setLinkState(up: Boolean, notifyApp: Boolean) { gadgetApps.onLinkChanged(up) }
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
            scope.launch {
                val link = connection
                if (link == null || !connected) { gadgetApps.completeOp(opId, dev.cameronpak.muser1.gadgetapps.Gadget.ERR_OFFLINE); return@launch }
                runCatching { link.sendText(text) }
                    .onSuccess { gadgetApps.completeOp(opId, 0) }
                    .onFailure { gadgetApps.completeOp(opId, dev.cameronpak.muser1.gadgetapps.Gadget.ERR_OFFLINE) }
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

    /** The Markdown guide Muse reads when apps are on. */
    private val appGuide: String
        get() = """
# Rabbit r1

A pocket gadget with a 2.9 inch portrait touchscreen (480 by 640), a speaker, a microphone, a side
button and a scroll wheel.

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

Alarms and timers: this device has its own. Use clock.set_timer and clock.set_alarm; they ring on
the device even with its screen off. Cards: display.show_weather, display.show_score,
display.show_card and display.show_briefing work while an app is not running.
"""

    private fun receiveExtra(link: MuseConnection, kind: String, data: org.json.JSONObject) {
        when (kind) {
            "status" -> screen.activityNote = data.optString("text")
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
                            runCatching {
                                val file = java.io.File(mediaDir, mediaName(address))
                                if (file.length() == 0L) {
                                    val open = java.net.URL(address).openConnection().apply { connectTimeout = 8000; readTimeout = 12000 }
                                    val bytes = open.getInputStream().use { it.readNBytes(3 * 1024 * 1024) }
                                    if (bytes.size > 200) file.writeBytes(bytes)
                                }
                                if (file.length() > 0) row.put("file", file.name)
                            }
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
    // Local addition: Muse sets this device's own alarms and timers (clock.* gadget commands).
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
            "weather" -> "**Weather**" + (if (word("location").isBlank()) "" else ": " + word("location")) + "\n" + listOf(word("condition"), word("temperature") + "Â°",
                word("rain_percent").takeIf { it.isNotBlank() }?.let { "$it% rain" }.orEmpty(), word("wind")).filter { it.isNotBlank() && it != "Â°" }.joinToString(" Â· ")
            "score" -> "**" + listOf(word("league"), word("status")).filter { it.isNotBlank() }.joinToString(" Â· ").ifBlank { "Score" } + "**\n" +
                word("away_team") + " " + word("away_score") + " Â· " + word("home_team") + " " + word("home_score") + (if (word("detail").isBlank()) "" else "\n" + word("detail"))
            else -> "**" + word("title") + "**" + (if (word("label").isBlank()) "" else " Â· " + word("label")) + "\n" + word("body")
        })
        scope.launch {
            val picture = cardPicture()
            if (isFinishing || isDestroyed) return@launch
            screen.showOverlay(AnswerCard(this@MainActivity, kind, params, MuseTheme.accentBright(this@MainActivity), picture) { screen.hideOverlay() })
        }
    }
    // Local addition: the gadget-app commands (app.* and files.*) plus device.guide's capabilities.
    private fun museCommand(link: MuseConnection, requestId: String, command: String, params: org.json.JSONObject) {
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
            "device.guide" -> link.commandResult(requestId, true, org.json.JSONObject()
                .put("format", "markdown")
                .put("guide", appGuide)
                .put("capabilities", capabilitiesJson()))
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
                link.commandResult(requestId, false, error = "invalid_params: headline or items required")
                return
            }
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
                else -> link.commandResult(requestId, false, error = "unknown command")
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
    private fun openLink(url: String) {
        if (!url.startsWith("http")) return
        leftForCamera = true // keep the Muse link while the page is open
        startActivity(Intent(this, WebActivity::class.java).putExtra("url", url))
    }

    // Local addition: pictures. Files from the Muse's machine are kept in files/media and referenced
    // from the history by a marker, which the conversation page draws as a grid.
    private val mediaDir get() = java.io.File(filesDir, "media").apply { mkdirs() }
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
     * Local addition: a note recorded on the voice-notes screen is kept on the device first, then sent as an
     * ordinary voice turn. If Muse is not connected or a turn is under way, it waits and goes out later.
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
                    screen.setBriefing(latestBriefing, loading = false, error = "Muse didn't return a briefing. Tap refresh to try again.")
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
            updateStatus(funText("ë‹µë³€ ë°›ëŠ” ì¤‘", "å¿œç­”ã‚’å—ä¿¡ä¸­", "Receiving reply"))
        }
        run {
            val stream = replyStreams.getOrPut(id) { ReplySpeechStream() }
            val parts = stream.update(fullReply, done)
            if (!quietMode && !replySpeechStopped && !museVoice) parts.forEach { part ->
                speech.enqueue(part.text, part.offset, { stream.text }, replyLanguage())
            }
            // Local addition: speak the finished reply in Muse's own voice; Android's voice is the fallback.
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
        val notice=UiText.text(this,"R1 ì•ŒëžŒÂ·íƒ€ì´ë¨¸ í™”ë©´ì—ì„œ í™•ì¸í•´ ì£¼ì„¸ìš”. ì•„ì§ ì„¤ì •ì„ í™•ì •í•˜ì§€ ì•Šì•˜ìŠµë‹ˆë‹¤.","R1ã®ã‚¢ãƒ©ãƒ¼ãƒ ç”»é¢ã§ç¢ºèªã—ã¦ãã ã•ã„ã€‚ã¾ã ç¢ºå®šã—ã¦ã„ã¾ã›ã‚“ã€‚","Confirm on the R1 clock screen. Not scheduled yet.")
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
        if (BuildConfig.DEMO) { networkStatus.showDemo(); showOfflineDemo(); return }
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
            store.importPendingToken()
            store.importPendingElevenLabs()
            if (store.credentials() == null) {
                updateStatus("NOT PAIRED")
                if (hasConversation) renderConversation()
                else screen.showNotice(if (store.sdkToken() == null) "SDK token needed.\nThen pair with Muse on your phone."
                    else "Hold the empty background, choose Pair with Muse, then add a gadget on your phone.")
                if (pairingRequested && getSystemService(android.bluetooth.BluetoothManager::class.java).adapter.isEnabled) startPairing()
            } else if(pairingRequested && repairPairingRequested) startPairing()
            else if (connection == null && !repairPairingRequested) connect()
        } catch (_: Exception) { updateStatus("SECURE STORAGE ERROR"); screen.showNotice("Couldn't open the device credentials.") }
        if (asleepLink) { asleepLink = false; sleepLock?.takeIf { it.isHeld }?.release() }
        if (leftForCamera || cameraFromService) {
            leftForCamera = false; cameraFromService = false
            // Still connected: a photo taken in the camera can go straight out.
            if (connected) screen.postDelayed({ sendPendingPhoto() }, 350)
        }
        pendingShortcut?.let { shortcut -> pendingShortcut = null; screen.post { runShortcut(shortcut) } }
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
        val user = UiText.text(this, "ì‚°ì±… ì¤€ë¹„ë¬¼ì„ ì•Œë ¤ì¤˜.", "æ•£æ­©ã®æŒã¡ç‰©ã‚’æ•™ãˆã¦ã€‚", "What should I bring for a walk?")
        val answer = UiText.text(this, "ë¬¼ê³¼ íŽ¸í•œ ì‹ ë°œì„ ì±™ê¸°ì„¸ìš”. ë‚ ì”¨ë„ í™•ì¸í•´ìš”.", "æ°´ã¨æ­©ãã‚„ã™ã„é´ã‚’ã€‚å¤©æ°—ã‚‚ç¢ºèªã—ã¾ã—ã‚‡ã†ã€‚", "Bring water and comfortable shoes. Check the weather before leaving.")
        val turn = when (scene) {
            "translate" -> ConversationTurn("ê°€ê¹Œìš´ ì¹´íŽ˜ê°€ ì–´ë””ì¸ê°€ìš”?", linkedMapOf("demo" to "è¿‘ãã®ã‚«ãƒ•ã‚§ã¯ã©ã“ã§ã™ã‹ï¼Ÿ"), "ì¼ë³¸ì–´")
            "photo" -> ConversationTurn(UiText.text(this,"[ì‚¬ì§„] ì´ ì•ˆë‚´ë¬¸ì„ ë²ˆì—­í•´ ì¤˜.","[å†™çœŸ] ã“ã®æ¡ˆå†…ã‚’ç¿»è¨³ã—ã¦ã€‚","[Photo] Translate this sign."), linkedMapOf("demo" to UiText.text(this,"OPEN 9:00â€“18:00\nì˜ì—…ì‹œê°„: ì˜¤ì „ 9ì‹œ~ì˜¤í›„ 6ì‹œ","OPEN 9:00â€“18:00\nå–¶æ¥­æ™‚é–“ï¼šåˆå‰9æ™‚ã€œåˆå¾Œ6æ™‚","OPEN 9:00â€“18:00\nOpening hours: 9 AM to 6 PM")))
            else -> ConversationTurn(user, linkedMapOf("demo" to answer))
        }
        history.add(turn); historyLoaded = true
        languageMode = LanguageMode(scene == "translate", InputLanguage.KOREAN, InputLanguage.JAPANESE)
        quietMode = scene != "avatar-speaking"; refreshLanguageControls(); refreshQuickControls(); renderConversation()
        status.text = "OFFLINE DEMO Â· SAMPLE DATA"
        scope.launch {
            historyStore.save(history)
            val memo = UiText.text(this@MainActivity,"ë¬¼ ì‚¬ê¸°\nì‚°ì±… ê²½ë¡œ í™•ì¸\nì¹´ë©”ë¼ ì¶©ì „","æ°´ã‚’è²·ã†\næ•£æ­©ã‚³ãƒ¼ã‚¹ã‚’ç¢ºèª\nã‚«ãƒ¡ãƒ©ã‚’å……é›»","Buy water\nCheck the walking route\nCharge the camera")
            LibraryStore(this@MainActivity).save(listOf(
                SavedItem("demo-favorite","favorite",user,answer,0),
                SavedItem("demo-memo","memo",UiText.text(this@MainActivity,"ì£¼ë§ ì¤€ë¹„","é€±æœ«ã®æº–å‚™","Weekend plan"),memo,0),
                SavedItem("demo-todo","todo",UiText.text(this@MainActivity,"ì£¼ë§ í•  ì¼","é€±æœ«ã®ã‚¿ã‚¹ã‚¯","Weekend checklist"),memo,0,memo.lines().mapIndexed { i,t -> TaskItem(t,i==0) })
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
                "keyboard" -> showComposer(UiText.text(this@MainActivity,"ì¼ë³¸ì–´ë¡œ ì¸ì‚¬í•˜ëŠ” ë²•ì„ ì•Œë ¤ì¤˜.","éŸ“å›½èªžã®æŒ¨æ‹¶ã‚’æ•™ãˆã¦ã€‚","How do I say hello in Korean?"))
                "tasks", "favorites" -> startActivity(Intent(this@MainActivity,LibraryActivity::class.java).putExtra("mode",if(scene=="tasks")2 else 1))
            }
        }
    }

    // ---- Local addition: Setup check (SetupDoctor) and side-button tap options ----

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
        MuseAlertDialogBuilder(this).setTitle(tr("Setup check"))
            .setItems(findings.map { (when (it.verdict) { true -> "âœ“ "; false -> "âœ— "; null -> "Â· " }) + it.title }.toTypedArray()) { _, which ->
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
        dialog.setNegativeButton("Close", null).show()
    }

    private fun runKeymapTest() {
        val before = SideButtonService.lastPairingKeyAt
        doctorKeymapTested = true
        screen.showNotice("Press and hold the side button for two secondsâ€¦")
        scope.launch {
            delay(6000)
            if (recording || sending || foreground !== this@MainActivity) return@launch // never clobber a live turn
            val seen = SideButtonService.lastPairingKeyAt != before
            updateStatus(if (seen) "SIDE BUTTON OK" else "NO PRESS SEEN")
        }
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

    private fun sideDoubleTapLabel() = when (getSharedPreferences("gadget_ui", MODE_PRIVATE).getString("side_button_double_tap", "none")) {
        "camera" -> "Camera"; "quiet" -> "Mute / unmute"; "notes" -> "Voice notes"; "tray" -> "Control tray"; else -> "Off"
    }

    private fun cycleSideDoubleTap() {
        val order = listOf("none", "camera", "quiet", "notes", "tray")
        val prefs = getSharedPreferences("gadget_ui", MODE_PRIVATE)
        prefs.edit().putString("side_button_double_tap", order[(order.indexOf(prefs.getString("side_button_double_tap", "none")) + 1).mod(order.size)]).apply()
    }

    internal fun toggleMuteFromService() {
        toggleReplyMute()
        if (::screen.isInitialized) screen.flashPill(if (quietMode) "Quiet mode on" else "Voice replies on", 3500)
    }

    internal fun runShortcut(shortcut: String) {
        if (!::screen.isInitialized || !simpleMode) return
        when (shortcut) {
            "notes" -> screen.openNotes()
            "tray" -> screen.openTray()
        }
    }

    private fun startPairing() {
        if (store.sdkToken() == null) { screen.showNotice("Install your SDK token securely over USB first."); return }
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
                    repairPairingRequested = false; disconnect(); connect()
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
            // Local addition: three windows with a visible countdown; a lapsed window reopens instead of dying quietly.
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
                pairing?.close(); pairing = null; repairPairingRequested = false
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
                if(!connected && connection==null) { reconnectAttempt=0;scheduleReconnect() }
            }
        }
        override fun onLost(network:android.net.Network) { runOnUiThread { if(network==lastValidatedNetwork)lastValidatedNetwork=null } }
    }
    private fun scheduleReconnect(authenticationRejected:Boolean=false) {
        if(!linkWanted || repairPairingRequested || connection!=null || reconnectJob?.isActive==true)return
        // Local change: never give up while this screen is showing; settle at the last wait.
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
        lateinit var current: MuseConnection
        current = MuseConnection(credentials, store.sdkToken(), store::save,
            { value -> runOnUiThread {
                if (connection !== current) return@runOnUiThread
                // Local change: while the Muse machine is asleep, keep that message steady between retries.
                if (!(museAsleep && value in setOf("Connecting", "Disconnected", "Connection lost"))) updateStatus(value.uppercase())
                if (value == "Disconnected" || value == "Connection lost") {
                    // A closed transport must not block connect() after the network recovers.
                    connection=null;connected=false
                    val wasSending=sending
                    stopContinuous(false);finishRecording(false)
                    sending=false;replySpeechStopped=true;speech.stop();sendJob?.cancel();turnTimeout?.cancel();transcriptFetch?.cancel()
                    transcriptPending=false
                    endBriefingRequest("Connection lost. Tap refresh to try again.")
                    if(hasConversation)renderConversation()
                    if(current.pairingRejected) {
                        screen.showNotice(funText("Muse ì¸ì¦ì„ ë‹¤ì‹œ ì—°ê²°í•´ì•¼ í•©ë‹ˆë‹¤.\në¹ˆ ë°°ê²½ì„ ê¸¸ê²Œ ëˆ„ë¥´ê³  â€˜Muse ë‹¤ì‹œ íŽ˜ì–´ë§â€™ì„ ì„ íƒí•˜ì„¸ìš”.\nëŒ€í™” ê¸°ë¡ê³¼ ìŒì„± ì„¤ì •ì€ ìœ ì§€ë©ë‹ˆë‹¤.",
                            "Museã®å†ãƒšã‚¢ãƒªãƒ³ã‚°ãŒå¿…è¦ã§ã™ã€‚\nèƒŒæ™¯ã‚’é•·æŠ¼ã—ã—ã¦ã€ŒMuseã¨å†ãƒšã‚¢ãƒªãƒ³ã‚°ã€ã‚’é¸ã‚“ã§ãã ã•ã„ã€‚å±¥æ­´ã¨éŸ³å£°è¨­å®šã¯ä¿æŒã•ã‚Œã¾ã™ã€‚",
                            "Muse pairing needs renewal.\nHold the background and choose Pair with Muse again. History and voice settings are preserved."))
                    } else scheduleReconnect(current.authenticationRejected)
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
            onOptions = { messageId, widgetId, labels -> val dark = asleepLink; runOnUiThread { wakeScreen() }; screen.postDelayed({
                if (connection !== current) return@postDelayed
                stayAwake()
                screen.showOptions(labels) { index ->
                    // As the SDK does: send the original label, tagged with which choice it was.
                    sendTypedMessage(labels[index], plainConversation = true, origin = org.json.JSONObject()
                        .put("kind", "options_widget").put("widget_id", widgetId).put("message_id", messageId)
                        .put("option_index", index).put("interaction_id", java.util.UUID.randomUUID().toString()))
                }
            }, if (dark) 1500L else 0L) })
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
                if (hasConversation) renderConversation() else screen.showIdle()
                sendPendingPhoto()
                noteRetry?.cancel(); noteRetry = scope.launch { delay(2500); sendWaitingNotes() }
                // Local addition: pull the paired Muse's own avatar and show it.
                screen.refreshAvatar()
                maybeShowWalkthrough()
                // Check now, then every few minutes while connected, so a changed avatar shows up by itself.
                avatarSyncJob?.cancel()
                avatarSyncJob = scope.launch(Dispatchers.IO) {
                    while (isActive && connection === current) {
                        AvatarSync.sync(applicationContext, current) { runOnUiThread { screen.refreshAvatar() } }
                        delay(AVATAR_CHECK_MS)
                    }
                }
            } catch (_: Exception) {
                if (connection === current) {
                    connection = null; connected = false
                    // Local change: a first attempt often fails (the Muse gateway answers 502 for a
                    // while), so keep retrying quietly before showing the error.
                    val asleep = current.vmState.equals("SUSPENDED", ignoreCase = true)
                    museAsleep = asleep
                    if (asleep) {
                        updateStatus("MUSE IS ASLEEP")
                        if (!hasConversation) screen.showNotice("Your Muse is asleep.\n\nOpen Muse on your phone to wake it. This r1 keeps trying and connects by itself.")
                    } else if (reconnectAttempt < 3) updateStatus("CONNECTING")
                    else { updateStatus("CONNECTION FAILED"); screen.showNotice("Couldn't connect to Muse.\n\nStill trying. Hold the empty background to check Wi-Fi.") }
                    scheduleReconnect()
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
        if(funModes.mode=="practice" && store.elevenLabs()==null){screen.showNotice(funText("ìŒì„± íšŒí™” ì—°ìŠµì—ëŠ” ElevenLabs ìŒì„± ì¸ì‹ ì„¤ì •ì´ í•„ìš”í•©ë‹ˆë‹¤. í‚¤ë³´ë“œë¡œë„ ì—°ìŠµí•  ìˆ˜ ìžˆìŠµë‹ˆë‹¤.","éŸ³å£°ç·´ç¿’ã«ã¯ElevenLabsã®è¨­å®šãŒå¿…è¦ã§ã™ã€‚æ–‡å­—ã§ã‚‚ç·´ç¿’ã§ãã¾ã™ã€‚","Voice practice needs ElevenLabs speech recognition. You can also practice with the keyboard."));return}
        if (!historyLoaded || recording || languageDialog?.isShowing == true || controls?.isShowing == true || clearDialog?.isShowing == true) return
        // The side button starts a normal turn; abandon any pending briefing request first.
        if (briefingRequestActive) sendJob?.cancel()
        endBriefingRequest()
        if (!connected || sending) {
            if (!connected) screen.showNotice(if (store.credentials() == null) "Pair this r1 with Muse on your phone first."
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
            updateStatus(if (automatic) "â— ë§ˆì´í¬ ì¼œì§ Â· ë§ì´ ëë‚˜ë©´ ìžë™ ë²ˆì—­" else "LISTENING")
            screen.showRecording(history)
        } catch (_: Exception) { recorder = null; updateStatus("MICROPHONE UNAVAILABLE") }
    }

    internal fun sideButtonNotice(text: String) { screen.showNotice(text) }

    internal val hasPlayback get() = speech.hasPlayback

    internal fun beginSideButtonRecording(pressedAt: Long = android.os.SystemClock.uptimeMillis()): Boolean {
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
                    updateStatus(UiText.text(this@MainActivity, "${tr(activeLanguageMode.input.label)} ìŒì„± ì¸ì‹ ì¤‘", "${tr(activeLanguageMode.input.label)} éŸ³å£°èªè­˜ä¸­", "Transcribing ${tr(activeLanguageMode.input.label)}"))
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
                    updateStatus(if (error is ElevenLabsFailure) "ìŒì„± ì¸ì‹ ì‹¤íŒ¨ (HTTP ${error.status})" else "ì¸ì‹Â·ì „ì†¡ ì‹¤íŒ¨")
                    screen.showNotice("ì—°ê²° ìƒíƒœì™€ ElevenLabs API ê¶Œí•œÂ·ìž”ì—¬ ì‚¬ìš©ëŸ‰ì„ í™•ì¸í•œ ë’¤ ë‹¤ì‹œ ë§í•´ ì£¼ì„¸ìš”.")
                }
            }
        }
        turnTimeout?.cancel()
        turnTimeout = scope.launch { delay(300_000); if (sending) timeoutTurn() }
    }

    private fun showComposer(preset: String? = null, plainConversation: Boolean = false, photo: PhotoQuestion.Request? = null) {
        if (recording || sending || !historyLoaded || composer != null) {
            screen.showNotice(UiText.text(this, "í˜„ìž¬ ìž‘ì—…ì´ ëë‚œ ë’¤ ìž…ë ¥í•´ ì£¼ì„¸ìš”.", "å‡¦ç†ãŒçµ‚ã‚ã£ã¦ã‹ã‚‰å…¥åŠ›ã—ã¦ãã ã•ã„ã€‚", "Wait for the current turn to finish.")); return
        }
        stopContinuous(); speech.stop()
        val input = android.widget.EditText(this).apply {
            setText(preset ?: typedDraft); setSelection(text.length)
            hint = UiText.text(this@MainActivity, "Museì—ê²Œ ë¬¼ì–´ë³´ì„¸ìš”", "Museã«è³ªå•ã—ã¦ãã ã•ã„", "Ask Muse")
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            filters = arrayOf(android.text.InputFilter.LengthFilter(if(photo == null) 4000 else 1000))
            minLines = 2; maxLines = 4; textSize = 16f
        }
        val dialog = MuseAlertDialogBuilder(this)
            .setTitle(if (photo == null) UiText.text(this, "ê¸€ë¡œ ëŒ€í™”", "æ–‡å­—ã§ä¼šè©±", "Type a message") else UiText.text(this, "ì‚¬ì§„ì— ì´ì–´ ì§ˆë¬¸", "å†™çœŸã«ç¶šã‘ã¦è³ªå•", "Follow up on photo"))
            .setMessage(if (photo != null) UiText.text(this, "ê°™ì€ ì‚¬ì§„ì„ ì§ˆë¬¸ê³¼ í•¨ê»˜ Museì— ë‹¤ì‹œ ë³´ëƒ…ë‹ˆë‹¤.", "åŒã˜å†™çœŸã‚’è³ªå•ã¨ä¸€ç·’ã«Museã¸å†é€ã—ã¾ã™ã€‚", "The same photo will be sent to Muse again with your question.") else null)
            .setView(input)
            .setNeutralButton(UiText.text(this, "ìž…ë ¥ ì–¸ì–´", "å…¥åŠ›è¨€èªž", "Language"), null)
            .setNegativeButton(UiText.text(this, "ë‹«ê¸°", "é–‰ã˜ã‚‹", "Close"), null)
            .setPositiveButton(UiText.text(this, "ë³´ë‚´ê¸°", "é€ä¿¡", "Send"), null).create()
        composer = dialog
        dialog.setOnDismissListener { typedDraft = input.text.toString(); composer = null }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                input.requestFocus()
                getSystemService(android.view.inputmethod.InputMethodManager::class.java).showInputMethodPicker()
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val message = input.text.toString().trim()
                if (message.isBlank()) { input.error = UiText.text(this, "ë‚´ìš©ì„ ìž…ë ¥í•´ ì£¼ì„¸ìš”", "å†…å®¹ã‚’å…¥åŠ›ã—ã¦ãã ã•ã„", "Enter a message"); return@setOnClickListener }
                if (((!connected || connection == null) && LocalClockCommand.parse(message,languageMode.interpreting)==null && ReminderCommand.parse(message,languageMode.interpreting)==null) || sending || recording) {
                    input.error = UiText.text(this, "Muse ì—°ê²° í›„ ë‹¤ì‹œ ë³´ë‚´ ì£¼ì„¸ìš”", "MuseæŽ¥ç¶šå¾Œã«å†åº¦é€ä¿¡ã—ã¦ãã ã•ã„", "Connect to Muse before sending"); return@setOnClickListener
                }
                if (photo == null) sendTypedMessage(message, plainConversation)
                else { PhotoQuestion.pending = photo.copy(question = message.take(1000)); sendPendingPhoto() }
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
        briefingRequestActive = false
        briefingCommandReceived = false
        briefingReplyBuffer.clear()
        sending = false
        turnTimeout?.cancel()
        connection?.finishTurn()
        screen.setBriefing(latestBriefing, loading = false, error = error)
    }

    private fun requestBriefing(
        prompt: String = BriefingPrompts.refresh(),
        statusLabel: String = "ASKING MUSE FOR TODAY'S BRIEFINGâ€¦",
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
                if (connection === current && briefingRequestActive) endBriefingRequest("Couldn't reach Muse. Tap refresh to try again.")
            }
        }
        turnTimeout?.cancel()
        turnTimeout = scope.launch {
            delay(90_000)
            endBriefingRequest("Briefing timed out. Tap refresh to try again.")
        }
    }

    private fun sendTypedMessage(message: String, plainConversation: Boolean = false, origin: org.json.JSONObject? = null) {
        // A tap from the briefing page starts a normal turn; abandon any pending briefing request
        // and stop its send, so two sendChat streams cannot race over the reply tracker.
        if (briefingRequestActive) {
            sendJob?.cancel()
            endBriefingRequest()
        }
        if (funModes.mode!="practice" && !plainConversation && handleLocalClock(message, false)) return
        val current = connection ?: return
        activeLanguageMode = if (plainConversation) languageMode.copy(interpreting = false) else languageMode
        localTranscript = true
        replySpeechStopped=false
        resetReplyStream()
        activeTurn = ConversationTurn(translationTarget = if (activeLanguageMode.interpreting) activeLanguageMode.target.label else null).also { it.user = message; history.add(it) }
        sending = true; transcriptPending = false; lastOwnSendAt = android.os.SystemClock.elapsedRealtime()
        historyStore.save(history); screen.jumpToLatest(); renderConversation()
        updateStatus(UiText.text(this, "Museì— ì „ì†¡ ì¤‘", "Museã«é€ä¿¡ä¸­", "Sending to Muse"))
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        startReplyWaiting()
        val payload = if(funModes.mode=="practice" && !plainConversation) practicePayload(message) else activeLanguageMode.message(message)
        sendJob = scope.launch {
            try { withContext(Dispatchers.IO) { current.sendText(payload, origin) } }
            catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                if (connection === current) {
                    sending = false; replySpeechStopped = true; speech.stop(); turnTimeout?.cancel()
                    releaseScreenAwake()
                    updateStatus("SEND FAILED")
                    screen.showNotice(UiText.text(this@MainActivity, "ì „ì†¡ì„ í™•ì¸í•˜ì§€ ëª»í–ˆìŠµë‹ˆë‹¤. ìžë™ ìž¬ì „ì†¡í•˜ì§€ ì•ŠìŠµë‹ˆë‹¤.", "é€ä¿¡ã‚’ç¢ºèªã§ãã¾ã›ã‚“ã§ã—ãŸã€‚è‡ªå‹•å†é€ã¯ã—ã¾ã›ã‚“ã€‚", "Delivery could not be confirmed. No automatic retry."))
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
        // Local addition: keep the photo so the conversation can show it as an instant-photo card, as the Charm does.
        val snapshot = if (simpleMode) runCatching { java.io.File(mediaDir, "photo-" + System.currentTimeMillis() + ".img").also { it.writeBytes(request.jpeg) }.name }.getOrNull() else null
        activeTurn = ConversationTurn().also { it.user = (if (snapshot != null) "[[r1_photo:$snapshot]] " else UiText.text(this, "[ì‚¬ì§„] ", "[å†™çœŸ] ", "[Photo] ")) + request.question; history.add(it) }
        sending = true; transcriptPending = false; lastOwnSendAt = android.os.SystemClock.elapsedRealtime()
        historyStore.save(history); screen.jumpToLatest(); renderConversation()
        updateStatus(UiText.text(this, "ì‚¬ì§„ì„ Museì— ì „ì†¡ ì¤‘", "å†™çœŸã‚’Museã«é€ä¿¡ä¸­", "Sending photo to Muse"))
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
                    screen.showNotice(UiText.text(this@MainActivity, "ì‚¬ì§„ ì „ì†¡ì„ í™•ì¸í•˜ì§€ ëª»í–ˆìŠµë‹ˆë‹¤. ìžë™ìœ¼ë¡œ ìž¬ì „ì†¡í•˜ì§€ ì•ŠìŠµë‹ˆë‹¤.", "å†™çœŸã®é€ä¿¡ã‚’ç¢ºèªã§ãã¾ã›ã‚“ã§ã—ãŸã€‚è‡ªå‹•å†é€ã¯ã—ã¾ã›ã‚“ã€‚", "Photo delivery could not be confirmed. It will not be resent automatically."))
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
                sideButtonNotice("Enable Side button controls in Android accessibility settings.\n\nOpen device controls, then Side button settings. You can still hold the character to talk.")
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
        continuous = false; resumeListening?.cancel(); sendJob?.cancel()
        if (recording) finishRecording(false)
        connected = false; sending = false; museBusy = false; replySpeechStopped=true; speech.stop(); turnTimeout?.cancel(); transcriptFetch?.cancel()
        lastOwnSendAt = 0L; lastForeignUserAt = 0L; lastForeignUserSeq = 0L; lastOwnUserSeq = 0L
        transcriptPending = false
        endBriefingRequest("Connection lost. Tap refresh to try again.")
        if (hasConversation && !recording) renderConversation()
        releaseScreenAwake();val previous=connection;connection=null;previous?.close()
    }
    /** A turn timed out. While the screen rests with the link kept alive, stay connected: a late answer or a Muse wake-up must still arrive. */
    private fun timeoutTurn() {
        if (asleepLink) { sending = false; replySpeechStopped = true; speech.stop(); transcriptPending = false; connection?.finishTurn(); releaseScreenAwake() }
        else disconnect()
        endBriefingRequest("Briefing timed out. Tap refresh to try again.")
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
        settingsDialog?.dismiss()
        quickDialog?.dismiss()
        composer?.dismiss()
        PhotoQuestion.pending = null
        sensors.unregisterListener(shakeListener)
        shake.reset()
        languageDialog?.dismiss()
        clearDialog?.dismiss()
        controls?.dismiss(); pairingConfirmDialog?.dismiss(); pairingConfirmDialog = null; pairingWindow?.cancel(); finishRecording(false); speech.stop(); pairing?.close(); pairing = null; bluetoothPage?.stop()
        // Local change: going to our own camera is not leaving. Dropping the connection there meant a
        // pause and "Connecting" on the way back.
        // Local change: the same when the screen merely went dark. A partial wake lock keeps the
        // processor up so the link and its keep-alive survive; it is released when the screen returns.
        val camera = leftForCamera || cameraFromService // the service's side-button camera must not drop the link either
        val dark = simpleMode && !camera && (sleepRequested || !getSystemService(android.os.PowerManager::class.java).isInteractive)
        if (dark) {
            asleepLink = true
            if (sleepLock == null) sleepLock = getSystemService(android.os.PowerManager::class.java).newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "muser1:link").apply { setReferenceCounted(false) }
            sleepLock?.acquire(12 * 60 * 60_000L)
            dimJob?.cancel()
            if (connection == null) scheduleReconnect()
        } else if (!camera) { disconnect(); scope.coroutineContext.cancelChildren() }
        super.onStop()
    }
    override fun onDestroy() { sleepLock?.takeIf { it.isHeld }?.release(); settingsDialog?.dismiss();pairingConfirmDialog?.dismiss();clockDialog?.dismiss();speech.close(); scope.cancel(); super.onDestroy() }
    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        clockPanel?.permissionResult(code,results)
        if (code == 2 && results.all { it == PackageManager.PERMISSION_GRANTED }) startPairing()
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
