/*
 * The Muse gadget app API (version 1.3), ported from the pinned upstream SDK:
 * facebookincubator/muse-gadget-sdk commit 69256cc992fa80d1f9b7148e7718c1809f9af60f,
 * esp32/components/muse_apps/sdk/api/api.capabilities.json.
 * Copyright (c) Meta Platforms, Inc. and affiliates. Licensed under Apache-2.0.
 */
package dev.cameronpak.muser1.gadgetapps

import org.json.JSONArray
import org.json.JSONObject

/** The gadget's machine-readable supported API: what a module may import and what the host offers. */
internal class GadgetApi internal constructor(
    val version: String,
    /** WAMR signature per function name, e.g. "ui_set" -> "(iii)i". */
    val functions: Map<String, String>,
    val limits: Limits,
    val icons: List<String>,
    val colors: List<String>,
    val permissions: List<String>,
    val features: List<String>,
    val apiParts: Int,
) {
    data class Limits(
        val moduleBytes: Int,
        val budgetBytes: Int,
        val instructions: Long,
        val instructionsStart: Long,
        val objects: Int,
        val styles: Int,
        val timers: Int,
        val ops: Int,
        val textBytes: Int,
        val readBytes: Int,
        val stateBytes: Int,
        val nameChars: Int,
        val logLineBytes: Int,
        val chatMessages: Int,
        val chatTextBytes: Int,
        val linePoints: Int,
        val frameRate: Int,
        val maxApps: Int,
    )

    /** The JSON served through app.api: functions, limits and the constants apps use. */
    fun capabilitiesJson(): String {
        val out = JSONObject().put("api", version)
        out.put("functions", JSONObject().apply { functions.forEach { (name, sig) -> put(name, sig) } })
        out.put("limits", JSONObject()
            .put("module_bytes", limits.moduleBytes)
            .put("budget_bytes", limits.budgetBytes)
            .put("instructions", limits.instructions)
            .put("instructions_start", limits.instructionsStart)
            .put("objects", limits.objects).put("styles", limits.styles).put("timers", limits.timers)
            .put("ops", limits.ops).put("text_bytes", limits.textBytes).put("read_bytes", limits.readBytes)
            .put("state_bytes", limits.stateBytes).put("name_chars", limits.nameChars)
            .put("log_line_bytes", limits.logLineBytes).put("chat_messages", limits.chatMessages)
            .put("chat_text_bytes", limits.chatTextBytes).put("line_points", limits.linePoints)
            .put("frame_rate", limits.frameRate).put("max_apps", limits.maxApps))
        out.put("events", JSONObject().apply {
            listOf(
                "UI" to Gadget.EV_UI, "BUTTON" to Gadget.EV_BUTTON, "KNOB" to Gadget.EV_KNOB,
                "TOUCH_DOWN" to Gadget.EV_TOUCH_DOWN, "TOUCH_MOVE" to Gadget.EV_TOUCH_MOVE,
                "TOUCH_UP" to Gadget.EV_TOUCH_UP, "GESTURE" to Gadget.EV_GESTURE,
                "TIMER" to Gadget.EV_TIMER, "DONE" to Gadget.EV_DONE, "CHAT" to Gadget.EV_CHAT,
                "MUSE" to Gadget.EV_MUSE, "SCREEN" to Gadget.EV_SCREEN,
                "CONNECTION" to Gadget.EV_CONNECTION,
            ).forEach { (name, value) -> put(name, value) }
        })
        out.put("widgets", JSONObject().apply {
            listOf(
                "obj" to Gadget.W_OBJ, "label" to Gadget.W_LABEL, "button" to Gadget.W_BUTTON,
                "arc" to Gadget.W_ARC, "bar" to Gadget.W_BAR, "slider" to Gadget.W_SLIDER,
                "switch" to Gadget.W_SWITCH, "checkbox" to Gadget.W_CHECKBOX,
                "roller" to Gadget.W_ROLLER, "dropdown" to Gadget.W_DROPDOWN,
                "textarea" to Gadget.W_TEXTAREA, "keyboard" to Gadget.W_KEYBOARD,
                "spinner" to Gadget.W_SPINNER, "canvas" to Gadget.W_CANVAS,
            ).forEach { (name, value) -> put(name, value) }
        })
        out.put("props", JSONObject().apply {
            fun add(name: String, code: Int, type: String, scope: String, access: String) {
                put(name, JSONArray().put(code).put(type).put(scope).put(access))
            }
            add("x", Gadget.P_X, "coord", "obj", "rw")
            add("y", Gadget.P_Y, "coord", "obj", "rw")
            add("width", Gadget.P_WIDTH, "coord", "obj", "rw")
            add("height", Gadget.P_HEIGHT, "coord", "obj", "rw")
            add("align", Gadget.P_ALIGN, "align", "obj", "rw")
            add("hidden", Gadget.P_HIDDEN, "bool", "obj", "rw")
            add("clickable", Gadget.P_CLICKABLE, "bool", "obj", "rw")
            add("checked", Gadget.P_CHECKED, "bool", "obj", "rw")
            add("disabled", Gadget.P_DISABLED, "bool", "obj", "rw")
            add("text", Gadget.P_TEXT, "text", "label", "rw")
            add("bg_color", Gadget.P_BG_COLOR, "rgb", "style", "rw")
            add("bg_opa", Gadget.P_BG_OPA, "opa", "style", "rw")
            add("border_color", Gadget.P_BORDER_COLOR, "rgb", "style", "rw")
            add("border_width", Gadget.P_BORDER_WIDTH, "int", "style", "rw")
            add("radius", Gadget.P_RADIUS, "int", "style", "rw")
            add("text_color", Gadget.P_TEXT_COLOR, "rgb", "style", "rw")
            add("text_font", Gadget.P_TEXT_FONT, "font", "style", "rw")
            add("text_align", Gadget.P_TEXT_ALIGN, "text_align", "style", "rw")
            add("value", Gadget.P_VALUE, "int", "value_widgets", "rw")
            add("min_value", Gadget.P_MIN_VALUE, "int", "value_widgets", "rw")
            add("max_value", Gadget.P_MAX_VALUE, "int", "value_widgets", "rw")
            add("selected", Gadget.P_SELECTED, "int", "roller_dropdown", "rw")
        })
        out.put("constants", supportedConstants())
        out.put("permissions", JSONArray(permissions))
        out.put("features", JSONArray(features))
        out.put("icons", JSONArray(icons))
        out.put("colors", JSONArray(colors))
        return out.toString()
    }

    private fun supportedConstants(): JSONObject = JSONObject().apply {
        val names = setOf(
            "ERR_ARG", "ERR_HANDLE", "ERR_NO_MEMORY", "ERR_LIMIT", "ERR_BUSY", "ERR_OFFLINE",
            "ERR_DENIED", "ERR_UNSUPPORTED", "ERR_TOO_LARGE", "ERR_NOT_FOUND", "ERR_TIMEOUT", "ERR_FAILED",
            "INFO_API_VERSION", "INFO_SCREEN_WIDTH", "INFO_SCREEN_HEIGHT", "INFO_ROUND", "INFO_SAFE_INSET",
            "INFO_TOUCH", "INFO_BUTTONS", "INFO_KNOB", "INFO_MEM_BUDGET", "INFO_MEM_USED", "INFO_CONNECTED",
            "STOP_USER", "STOP_REPLACED", "STOP_CALL", "STOP_VIDEO", "STOP_EXIT", "STOP_UPDATE",
            "BUTTON_PRIMARY", "BTN_DOWN", "BTN_UP", "BTN_LONG",
            "GESTURE_LEFT", "GESTURE_RIGHT", "GESTURE_UP", "GESTURE_DOWN",
            "MUSE_IDLE", "MUSE_LISTENING", "MUSE_THINKING", "MUSE_SPEAKING", "MUSE_ERROR",
            "CHAT_MESSAGE", "CHAT_TEXT", "CHAT_DONE", "CHAT_BUSY", "CHAT_CONNECTED",
            "CHAT_INFO_ROLE", "CHAT_INFO_LENGTH", "CHAT_INFO_DONE", "CHAT_INFO_TRUNCATED",
            "ROLE_USER", "ROLE_MUSE", "ROLE_APP",
            "UI_CLICKED", "UI_PRESSED", "UI_RELEASED", "UI_LONG_PRESSED", "UI_VALUE_CHANGED",
            "UI_FOCUSED", "UI_DEFOCUSED", "UI_READY", "UI_CANCEL", "UI_SCROLL_END", "UI_ANIM_DONE",
            "PART_MAIN", "PART_INDICATOR", "PART_KNOB", "PART_SELECTED",
            "STATE_DEFAULT", "STATE_CHECKED", "STATE_FOCUSED", "STATE_PRESSED", "STATE_DISABLED", "STATE_EDITED",
            "ALIGN_DEFAULT", "ALIGN_TOP_LEFT", "ALIGN_TOP_MID", "ALIGN_TOP_RIGHT", "ALIGN_BOTTOM_LEFT",
            "ALIGN_BOTTOM_MID", "ALIGN_BOTTOM_RIGHT", "ALIGN_LEFT_MID", "ALIGN_RIGHT_MID", "ALIGN_CENTER",
            "FONT_DEFAULT", "FONT_14", "FONT_16", "FONT_20", "FONT_28", "FONT_48",
            "EASE_LINEAR", "EASE_IN", "EASE_OUT", "EASE_IN_OUT", "EASE_OVERSHOOT", "EASE_BOUNCE", "EASE_STEP",
            "ANIM_REPEAT", "ANIM_REVERSE", "W_CHART_NONE", "W_CHART_LINE", "W_CHART_BAR",
            "W_OBJ", "W_LABEL", "W_BUTTON", "W_ARC", "W_BAR", "W_SLIDER", "W_SWITCH", "W_CHECKBOX",
            "W_ROLLER", "W_DROPDOWN", "W_TEXTAREA", "W_KEYBOARD", "W_SPINNER", "W_CANVAS",
            "P_X", "P_Y", "P_WIDTH", "P_HEIGHT", "P_ALIGN", "P_HIDDEN", "P_CLICKABLE", "P_CHECKED",
            "P_DISABLED", "P_TEXT", "P_BG_COLOR", "P_BG_OPA", "P_BORDER_COLOR", "P_BORDER_WIDTH",
            "P_RADIUS", "P_TEXT_COLOR", "P_TEXT_FONT", "P_TEXT_ALIGN", "P_VALUE", "P_MIN_VALUE",
            "P_MAX_VALUE", "P_SELECTED",
        )
        for (field in Gadget::class.java.declaredFields) {
            if (field.name in names && field.type == Int::class.javaPrimitiveType) {
                put(field.name, field.getInt(null))
            }
        }
    }

    /** Parsed WAMR signature: parameter kinds ("i", "I", "f", "$", "*", "~") and result. */
    fun parseSignature(name: String): Pair<CharArray, Char>? {
        val sig = functions[name] ?: return null
        val open = sig.indexOf('(')
        val close = sig.lastIndexOf(')')
        if (open != 0 || close < 0) return null
        val params = sig.substring(1, close).toCharArray()
        val result = sig.substring(close + 1).firstOrNull()
        return params to (result ?: 'v')
    }

    companion object {
        /** Pinned SDK API 1.3: the function table the gadget embeds and serves via app.api. */
        val V1_3: GadgetApi = build()

        private fun build(): GadgetApi {
            val functions = linkedMapOf(
                "sys_millis" to "()i", "sys_time" to "()I", "sys_log" to "(\$)",
                "sys_info" to "(i)i", "sys_random" to "()i", "sys_timer" to "(iii)i",
                "sys_timer_stop" to "(i)i", "sys_frame_rate" to "(i)i", "sys_keep_awake" to "(i)",
                "sys_exit" to "()", "sys_brightness" to "(i)i",
                "ui_create" to "(ii)i", "ui_delete" to "(i)i", "ui_clean" to "(i)i",
                "ui_set" to "(iii)i", "ui_get" to "(ii)i", "ui_set_text" to "(ii$)i",
                "ui_get_text" to "(ii*~)i", "ui_on" to "(ii)i", "ui_align" to "(iiii)i",
                "ui_align_to" to "(iiiii)i", "ui_set_parent" to "(ii)i", "ui_grid" to "(i$$)i",
                "ui_grid_cell" to "(iiiii)i", "ui_scroll_to" to "(iiii)i", "ui_roller_select" to "(iii)i",
                "ui_scroll_to_view" to "(ii)i", "ui_navigation" to "(i)i", "ui_text_width" to "(i$)i",
                "ui_text_height" to "(ii$)i", "ui_span" to "(ii)i", "ui_fit_text" to "(iii)i",
                "ui_image_load" to "(i$)i", "ui_image_set" to "(i*~)i", "ui_line_points" to "(i*~)i",
                "ui_chart_series" to "(ii)i", "ui_chart_set" to "(ii*~)i", "ui_chart_push" to "(iii)i",
                "ui_table_cell" to "(iii$)i", "ui_table_column_width" to "(iii)i",
                "ui_scale_needle" to "(iiii)i", "ui_style" to "(iiii)i", "ui_style_create" to "()i",
                "ui_style_set" to "(iii)i", "ui_style_add" to "(iii)i", "ui_animate" to "(iiiii)i",
                "ui_animate_stop" to "(ii)i",
                "cv_fill" to "(ii)i", "cv_opa" to "(ii)i", "cv_rect" to "(iiiiiii)i",
                "cv_rect_style" to "(iiiiii)i", "cv_border" to "(iiiiiiii)i", "cv_line" to "(iiiiiii)i",
                "cv_arc" to "(iiiiiiii)i", "cv_triangle" to "(iiiiiiii)i", "cv_text" to "(iiiiiii$)i",
                "cv_pixels" to "(iiiii*~)i",
                "muse_mode" to "()i", "muse_caption" to "(*~)i", "muse_talk_key" to "(i)",
                "chat_open" to "()i", "chat_close" to "()", "chat_latest" to "(i)i",
                "chat_info" to "(ii)i", "chat_text" to "(ii*~)i", "chat_send" to "(\$)i",
                "file_read" to "(\$i*~)i", "state_save" to "(\$*~)i", "state_load" to "(\$*~)i",
                "dev_count" to "()i", "dev_name" to "(i*~)i", "dev_find" to "(\$)i",
                "dev_describe" to "(i*~)i", "dev_field" to "(i$)i", "dev_read" to "(i*~)i",
                "dev_open" to "(ii)i", "dev_take" to "(i*~)i", "dev_close" to "(i)i",
                "dev_action" to "(i$)i", "dev_call" to "(ii*~$)i", "dev_event" to "(i$)i",
            )
            val limits = Limits(
                moduleBytes = 262144, budgetBytes = 2 * 1024 * 1024,
                instructions = 4_000_000L, instructionsStart = 16_000_000L,
                objects = 256, styles = 32, timers = 8, ops = 4,
                textBytes = 4096, readBytes = 65536, stateBytes = 65536, nameChars = 32,
                logLineBytes = 200, chatMessages = 8, chatTextBytes = 4096,
                linePoints = 64, frameRate = 30, maxApps = 24,
            )
            val supportedFunctions = setOf(
                "sys_millis", "sys_time", "sys_log", "sys_info", "sys_random", "sys_timer",
                "sys_timer_stop", "sys_frame_rate", "sys_keep_awake", "sys_exit", "sys_brightness",
                "ui_create", "ui_delete", "ui_clean", "ui_set", "ui_get", "ui_set_text", "ui_get_text",
                "ui_on", "ui_align", "ui_align_to", "ui_set_parent", "ui_text_width", "ui_text_height",
                "ui_span", "ui_fit_text", "ui_style", "ui_style_create", "ui_style_set", "ui_style_add",
                "ui_animate", "ui_animate_stop",
                "cv_fill", "cv_opa", "cv_rect", "cv_rect_style", "cv_border", "cv_line", "cv_arc",
                "cv_triangle", "cv_text", "cv_pixels",
                "muse_mode", "muse_caption", "chat_open", "chat_close", "chat_latest", "chat_info",
                "chat_text", "chat_send", "file_read", "state_save", "state_load",
            )
            return GadgetApi(
                version = "1.3", functions = functions.filterKeys { it in supportedFunctions }, limits = limits,
                icons = listOf("timer", "clock", "calendar", "check", "list", "note", "chat", "mic", "music",
                    "heart", "pulse", "moon", "sun", "cloud", "drop", "leaf", "bolt", "star", "spark", "smile",
                    "game", "dice", "target", "bricks", "book", "chart", "compass", "globe", "cup", "bell",
                    "home", "pin", "camera", "flag", "wind"),
                colors = listOf("red", "orange", "yellow", "green", "mint", "teal", "blue", "indigo",
                    "purple", "pink", "brown", "gray"),
                permissions = listOf("chat.read", "chat.send", "files.home", "files.gadget"),
                features = listOf("touch", "rect", "nav"),
                apiParts = 1,
            )
        }
    }
}

/** The manifest every app carries in its gadget.manifest custom section. */
internal data class GadgetManifest(
    val api: String,
    val name: String,
    val title: String,
    val icon: String,
    val color: String,
    val requires: List<String>,
    val uses: List<String>,
) {
    fun toJson(): String = JSONObject()
        .put("api", api).put("name", name)
        .put("title", title).put("icon", icon).put("color", color)
        .put("requires", JSONArray(requires)).put("uses", JSONArray(uses)).toString()
}

/** Why an app was refused or stopped, as app.run and app.status report. */
internal sealed class Refusal(code: String, val detail: String) : RuntimeException(detail) {
    val code: String = code
    class Manifest(message: String) : Refusal("refused", message)
    class Invalid(message: String) : Refusal("invalid_app", message)
    class Trapped(message: String) : Refusal("app_trapped", message)
    class Fetch(message: String) : Refusal("fetch_failed", message)
    class OutOfMemory(message: String) : Refusal("out_of_memory", message)
    class Busy(message: String) : Refusal("busy", message)
    class BadRequest(code: String, message: String) : Refusal(code, message)
}

/** Constants from gadget.h, values fixed by the pinned API revision. */
internal object Gadget {
    // Events (on_event type).
    const val EV_UI = 1; const val EV_BUTTON = 2; const val EV_KNOB = 3
    const val EV_TOUCH_DOWN = 4; const val EV_TOUCH_MOVE = 5; const val EV_TOUCH_UP = 6
    const val EV_GESTURE = 7; const val EV_TIMER = 8; const val EV_DONE = 9
    const val EV_CHAT = 10; const val EV_MUSE = 11; const val EV_DEV_DATA = 12
    const val EV_DEV_EVENT = 13; const val EV_SCREEN = 14; const val EV_CONNECTION = 15

    // Errors.
    const val ERR_ARG = -1; const val ERR_HANDLE = -2; const val ERR_NO_MEMORY = -3
    const val ERR_LIMIT = -4; const val ERR_BUSY = -5; const val ERR_OFFLINE = -6
    const val ERR_DENIED = -7; const val ERR_UNSUPPORTED = -8; const val ERR_TOO_LARGE = -9
    const val ERR_NOT_FOUND = -10; const val ERR_TIMEOUT = -11; const val ERR_FAILED = -12
    const val UI_INVALID = Int.MIN_VALUE

    // sys_info keys.
    const val INFO_API_VERSION = 1; const val INFO_SCREEN_WIDTH = 2; const val INFO_SCREEN_HEIGHT = 3
    const val INFO_ROUND = 4; const val INFO_SAFE_INSET = 5; const val INFO_TOUCH = 6
    const val INFO_BUTTONS = 7; const val INFO_KNOB = 8; const val INFO_MEM_BUDGET = 10
    const val INFO_MEM_USED = 11; const val INFO_CONNECTED = 12

    // Stop reasons (on_stop).
    const val STOP_USER = 1; const val STOP_REPLACED = 2; const val STOP_CALL = 3
    const val STOP_VIDEO = 4; const val STOP_EXIT = 5; const val STOP_UPDATE = 6

    // Buttons.
    const val BUTTON_PRIMARY = 1; const val BUTTON_SECONDARY = 2; const val BUTTON_UP = 3
    const val BUTTON_DOWN = 4; const val BUTTON_LEFT = 5; const val BUTTON_RIGHT = 6
    const val BUTTON_ENTER = 7; const val BUTTON_BACK = 8
    const val BTN_DOWN = 1; const val BTN_UP = 2; const val BTN_LONG = 3

    // Gestures.
    const val GESTURE_LEFT = 1; const val GESTURE_RIGHT = 2; const val GESTURE_UP = 3; const val GESTURE_DOWN = 4

    // Muse mode.
    const val MUSE_IDLE = 0; const val MUSE_LISTENING = 1; const val MUSE_THINKING = 2
    const val MUSE_SPEAKING = 3; const val MUSE_ERROR = 4

    // Chat events.
    const val CHAT_MESSAGE = 1; const val CHAT_TEXT = 2; const val CHAT_DONE = 3
    const val CHAT_BUSY = 4; const val CHAT_CONNECTED = 5
    const val CHAT_INFO_ROLE = 1; const val CHAT_INFO_LENGTH = 2; const val CHAT_INFO_DONE = 3
    const val CHAT_INFO_TRUNCATED = 4
    const val ROLE_USER = 1; const val ROLE_MUSE = 2; const val ROLE_APP = 3

    // UI object events (ui_on bits).
    const val UI_CLICKED = 1; const val UI_PRESSED = 2; const val UI_RELEASED = 4
    const val UI_LONG_PRESSED = 8; const val UI_VALUE_CHANGED = 16; const val UI_FOCUSED = 32
    const val UI_DEFOCUSED = 64; const val UI_READY = 128; const val UI_CANCEL = 256
    const val UI_SCROLL_END = 512; const val UI_ANIM_DONE = 1024
    const val UI_LOADED = 2048; const val UI_LOAD_FAILED = 4096

    // Alignment.
    const val ALIGN_DEFAULT = 0; const val ALIGN_TOP_LEFT = 1; const val ALIGN_TOP_MID = 2
    const val ALIGN_TOP_RIGHT = 3; const val ALIGN_BOTTOM_LEFT = 4; const val ALIGN_BOTTOM_MID = 5
    const val ALIGN_BOTTOM_RIGHT = 6; const val ALIGN_LEFT_MID = 7; const val ALIGN_RIGHT_MID = 8
    const val ALIGN_CENTER = 9
    const val ALIGN_OUT_TOP_LEFT = 10; const val ALIGN_OUT_BOTTOM_MID = 14; const val ALIGN_OUT_LEFT_MID = 17
    const val ALIGN_OUT_RIGHT_MID = 20

    // Fonts.
    const val FONT_DEFAULT = 0; const val FONT_14 = 1; const val FONT_16 = 2
    const val FONT_20 = 3; const val FONT_28 = 4; const val FONT_48 = 5

    // Easing and animation flags.
    const val EASE_LINEAR = 0; const val EASE_IN = 1; const val EASE_OUT = 2
    const val EASE_IN_OUT = 3; const val EASE_OVERSHOOT = 4; const val EASE_BOUNCE = 5; const val EASE_STEP = 6
    const val ANIM_REPEAT = 256; const val ANIM_REVERSE = 512

    const val W_CHART_NONE = 0; const val W_CHART_LINE = 1; const val W_CHART_BAR = 2

    // Widget types (ui_create type).
    const val W_OBJ = 1; const val W_LABEL = 2; const val W_BUTTON = 3; const val W_IMAGE = 4
    const val W_LINE = 5; const val W_ARC = 6; const val W_BAR = 7; const val W_SLIDER = 8
    const val W_SWITCH = 9; const val W_CHECKBOX = 10; const val W_ROLLER = 11; const val W_DROPDOWN = 12
    const val W_TEXTAREA = 13; const val W_KEYBOARD = 14; const val W_SCALE = 15; const val W_SPINNER = 16
    const val W_CHART = 17; const val W_TABLE = 18; const val W_CANVAS = 19

    // Properties (ui_set/ui_get prop). Object-level.
    const val P_X = 1; const val P_Y = 2; const val P_WIDTH = 3; const val P_HEIGHT = 4
    const val P_MIN_WIDTH = 5; const val P_MAX_WIDTH = 6; const val P_MIN_HEIGHT = 7; const val P_MAX_HEIGHT = 8
    const val P_ALIGN = 9; const val P_HIDDEN = 10; const val P_CLICKABLE = 11; const val P_SCROLLABLE = 12
    const val P_CHECKABLE = 13; const val P_EVENT_BUBBLE = 14; const val P_FLOATING = 15
    const val P_CHECKED = 16; const val P_DISABLED = 17; const val P_SCROLL_DIR = 18
    const val P_SCROLLBAR_MODE = 19; const val P_SCROLL_SNAP_X = 20; const val P_SCROLL_SNAP_Y = 21
    const val P_SCROLL_X = 22; const val P_SCROLL_Y = 23; const val P_INDEX = 24; const val P_CHILD_COUNT = 25
    const val P_LAYOUT = 26; const val P_FLEX_FLOW = 27; const val P_FLEX_MAIN_PLACE = 28
    const val P_FLEX_CROSS_PLACE = 29; const val P_FLEX_TRACK_PLACE = 30; const val P_FLEX_GROW = 31

    // Style properties.
    const val P_BG_COLOR = 100; const val P_BG_OPA = 101; const val P_BG_GRAD_COLOR = 102
    const val P_BG_GRAD_DIR = 103; const val P_BORDER_COLOR = 104; const val P_BORDER_WIDTH = 105
    const val P_BORDER_OPA = 106; const val P_BORDER_SIDE = 107; const val P_OUTLINE_COLOR = 108
    const val P_OUTLINE_WIDTH = 109; const val P_OUTLINE_PAD = 110; const val P_SHADOW_COLOR = 111
    const val P_SHADOW_WIDTH = 112; const val P_SHADOW_OPA = 113; const val P_SHADOW_OFFSET_X = 114
    const val P_SHADOW_OFFSET_Y = 115; const val P_SHADOW_SPREAD = 116; const val P_RADIUS = 117
    const val P_PAD_ALL = 118; const val P_PAD_LEFT = 119; const val P_PAD_RIGHT = 120
    const val P_PAD_TOP = 121; const val P_PAD_BOTTOM = 122; const val P_PAD_ROW = 123; const val P_PAD_COLUMN = 124
    const val P_TEXT_COLOR = 125; const val P_TEXT_OPA = 126; const val P_TEXT_FONT = 127
    const val P_TEXT_ALIGN = 128; const val P_TEXT_LETTER_SPACE = 129; const val P_TEXT_LINE_SPACE = 130
    const val P_TEXT_DECOR = 131; const val P_LINE_COLOR = 132; const val P_LINE_WIDTH = 133
    const val P_LINE_OPA = 134; const val P_LINE_ROUNDED = 135; const val P_LINE_DASH_WIDTH = 136
    const val P_LINE_DASH_GAP = 137; const val P_ARC_COLOR = 138; const val P_ARC_WIDTH = 139
    const val P_ARC_OPA = 140; const val P_ARC_ROUNDED = 141; const val P_IMAGE_OPA = 142
    const val P_IMAGE_RECOLOR = 143; const val P_IMAGE_RECOLOR_OPA = 144; const val P_OPA = 145
    const val P_TRANSFORM_ROTATION = 146; const val P_TRANSFORM_SCALE = 147; const val P_TRANSFORM_PIVOT_X = 148
    const val P_TRANSFORM_PIVOT_Y = 149; const val P_TRANSLATE_X = 150; const val P_TRANSLATE_Y = 151
    const val P_LENGTH = 152; const val P_CLIP_CORNER = 153; const val P_ANIM_DURATION = 154

    // Widget-specific properties.
    const val P_TEXT = 200; const val P_LONG_MODE = 201; const val P_VALUE = 202
    const val P_MIN_VALUE = 203; const val P_MAX_VALUE = 204; const val P_START_VALUE = 205
    const val P_BAR_MODE = 206; const val P_ORIENTATION = 207; const val P_ARC_MODE = 208
    const val P_START_ANGLE = 209; const val P_END_ANGLE = 210; const val P_BG_START_ANGLE = 211
    const val P_BG_END_ANGLE = 212; const val P_ROTATION = 213; const val P_OPTIONS = 214
    const val P_SELECTED = 215; const val P_VISIBLE_ROWS = 216; const val P_INFINITE = 217
    const val P_LIST_DIR = 218; const val P_PLACEHOLDER = 219; const val P_ONE_LINE = 220
    const val P_PASSWORD = 221; const val P_MAX_LENGTH = 222; const val P_ACCEPTED_CHARS = 223
    const val P_CURSOR_POS = 224; const val P_TEXTAREA = 225; const val P_KEYBOARD_MODE = 226
    const val P_SCALE_MODE = 227; const val P_TOTAL_TICKS = 228; const val P_MAJOR_TICK_EVERY = 229
    const val P_LABEL_SHOW = 230; const val P_ANGLE_RANGE = 231; const val P_SPIN_TIME = 232
    const val P_ARC_SWEEP = 233; const val P_CHART_TYPE = 234; const val P_POINT_COUNT = 235
    const val P_UPDATE_MODE = 236; const val P_HOR_DIV_LINES = 237; const val P_VER_DIV_LINES = 238
    const val P_ROW_COUNT = 239; const val P_COLUMN_COUNT = 240; const val P_IMAGE_SCALE = 241
    const val P_OFFSET_X = 242; const val P_OFFSET_Y = 243; const val P_INNER_ALIGN = 244; const val P_Y_INVERT = 245

    // Parts and states (ui_style selector).
    const val PART_MAIN = 0; const val PART_SCROLLBAR = 256; const val PART_INDICATOR = 512
    const val PART_KNOB = 768; const val PART_SELECTED = 1024; const val PART_ITEMS = 1280
    const val PART_CURSOR = 1536
    const val STATE_DEFAULT = 0; const val STATE_CHECKED = 1; const val STATE_FOCUSED = 2
    const val STATE_PRESSED = 4; const val STATE_DISABLED = 8; const val STATE_EDITED = 16

    // Special coordinate values.
    const val SIZE_CONTENT = 0x2FFFFFFF
    const val PCT_BASE = 0x20000000
    const val RADIUS_CIRCLE = 0x7FFF
    const val OPA_TRANSP = 0; const val OPA_COVER = 255

    // Scroll directions, long modes, gradient directions and other enums the examples touch.
    const val DIR_NONE = 0; const val DIR_LEFT = 1; const val DIR_RIGHT = 2; const val DIR_TOP = 4
    const val DIR_BOTTOM = 8; const val DIR_HOR = 3; const val DIR_VER = 12; const val DIR_ALL = 15
    const val LONG_WRAP = 0; const val LONG_DOTS = 1; const val LONG_SCROLL = 2
    const val LONG_SCROLL_CIRCULAR = 3; const val LONG_CLIP = 4
    const val GRAD_NONE = 0; const val GRAD_VER = 1; const val GRAD_HOR = 2
    const val ARC_NORMAL = 0; const val ARC_SYMMETRICAL = 1; const val ARC_REVERSE = 2
    const val BAR_NORMAL = 0; const val BAR_SYMMETRICAL = 1; const val BAR_RANGE = 2
    const val ORIENT_AUTO = 0; const val ORIENT_HORIZONTAL = 1; const val ORIENT_VERTICAL = 2
    const val IMAGE_CENTER = 0; const val IMAGE_TOP_LEFT = 1; const val IMAGE_STRETCH = 2
    const val IMAGE_TILE = 3; const val IMAGE_CONTAIN = 4; const val IMAGE_COVER = 5
    const val KB_TEXT_LOWER = 0; const val KB_TEXT_UPPER = 1; const val KB_SPECIAL = 2; const val KB_NUMBER = 3

    fun isPct(value: Int) = value and 0xE0000000.toInt() == PCT_BASE
    fun pctOf(value: Int) = value and 0x1FFFFFFF
    fun pct(percent: Int) = PCT_BASE + percent
}

/** The manifest's launcher colour as the palette's ARGB, for the launcher's disc. */
internal fun launcherColor(name: String?): Int = when (name) {
    "red" -> 0xC05A50; "orange" -> 0xC98243; "yellow" -> 0xC7A252; "green" -> 0x5FA87D
    "mint" -> 0x7FB896; "teal" -> 0x5FA8A0; "blue" -> 0x5E7FA6; "indigo" -> 0x66729E
    "purple" -> 0x8E6FB0; "pink" -> 0xC07995; "brown" -> 0x9C7B5E; "gray" -> 0x8E8CA8
    else -> 0x5E7FA6
}
