package com.kotobalens.ui

import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * One small set of line icons drawn for this app: 24 grid, 1.75 stroke, round ends. Tinted by Icon().
 * Kept in code (a few hundred bytes) instead of an icon library.
 */
object KIcons {
    private fun icon(name: String, vararg paths: String): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            for (d in paths) addPath(
                pathData = addPathNodes(d), stroke = SolidColor(androidx.compose.ui.graphics.Color.Black),
                strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
            )
        }.build()

    private const val CIRCLE = "M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18z"

    val Home = icon("home", "M4 10.5 12 4l8 6.5V19a1 1 0 0 1-1 1h-4.5v-5.5h-5V20H5a1 1 0 0 1-1-1z")
    val History = icon("history", CIRCLE, "M12 7.5V12l3 2")
    val Learn = icon("learn", "M4 5.5A1.5 1.5 0 0 1 5.5 4H11v15.5H5.5A1.5 1.5 0 0 1 4 18z",
        "M20 5.5A1.5 1.5 0 0 0 18.5 4H13v15.5h5.5A1.5 1.5 0 0 0 20 18z")
    val Clip = icon("clip", "M4 8.5a2 2 0 0 1 2-2h2L9.5 4.5h5L16 6.5h2a2 2 0 0 1 2 2V18a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2z",
        "M12 9.5a3.5 3.5 0 1 0 0 7a3.5 3.5 0 1 0 0-7z")
    val Settings = icon("settings", "M4 7h9", "M17 7h3", "M15 5v4", "M4 17h3", "M11 17h9", "M9 15v4")
    val Play = icon("play", "M8 5.5v13l10-6.5z")
    val Pause = icon("pause", "M8.5 5.5v13", "M15.5 5.5v13")
    val Check = icon("check", "M5 12.5l4.5 4.5L19 7.5")
    val Info = icon("info", CIRCLE, "M12 11v5", "M12 8h.01")
    val Question = icon("question", CIRCLE, "M9.5 9.5a2.5 2.5 0 1 1 3.4 2.3c-.6.3-.9.8-.9 1.4v.6", "M12 17h.01")
    val Battery = icon("battery", "M3 8.5a2 2 0 0 1 2-2h11a2 2 0 0 1 2 2v7a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z", "M21 10.5v3")
    val Repeat = icon("repeat", "M17 3.5l3 3-3 3", "M4 11.5v-1a4 4 0 0 1 4-4h12", "M7 20.5l-3-3 3-3", "M20 12.5v1a4 4 0 0 1-4 4H4")
    val Mic = icon("mic", "M12 3.5a3 3 0 0 0-3 3V12a3 3 0 0 0 6 0V6.5a3 3 0 0 0-3-3z", "M5.5 11.5a6.5 6.5 0 0 0 13 0", "M12 18v2.5")
    val Look = icon("look", "M2.5 12S6 5.5 12 5.5 21.5 12 21.5 12 18 18.5 12 18.5 2.5 12 2.5 12z",
        "M12 9.5a2.5 2.5 0 1 0 0 5a2.5 2.5 0 1 0 0-5z")
    val Chat = icon("chat", "M4.5 5.5h15v10.5H10l-5.5 4z")
    val Slow = icon("slow", "M4.5 17.5a7.5 7.5 0 1 1 15 0", "M12 17.5 9 12.5")
    val ChevronRight = icon("chevron_right", "M9.5 6l6 6-6 6")
    val Back = icon("back", "M14.5 6l-6 6 6 6")
    val Agenda = icon("agenda", "M4.5 7.5a2 2 0 0 1 2-2h11a2 2 0 0 1 2 2V18a2 2 0 0 1-2 2h-11a2 2 0 0 1-2-2z", "M4.5 10h15", "M8.5 3.5v4", "M15.5 3.5v4")
    val Bell = icon("bell", "M6 16.5V11a6 6 0 0 1 12 0v5.5l1.5 2h-15z", "M10 21h4")
    val Timer = icon("timer", "M12 6.5a7 7 0 1 0 0 14a7 7 0 1 0 0-14z", "M12 10v3.5l2 1.5", "M9.5 3.5h5")
    val Pin = icon("pin", "M12 21s6.5-5.7 6.5-11a6.5 6.5 0 0 0-13 0c0 5.300 6.500 11 6.500 11z", "M12 7.5a2.5 2.5 0 1 0 0 5a2.5 2.5 0 1 0 0-5z")
    val Plus = icon("plus", "M12 5v14", "M5 12h14")
    val Send = icon("send", "M12 19V5", "M6 11l6-6 6 6")
    val ChevronDown = icon("chevron_down", "M6 9.5l6 6 6-6")
    val Gear = icon("gear", "M12 8.8a3.2 3.2 0 1 0 0 6.4a3.2 3.2 0 1 0 0-6.4z",
        "M10.300 3.500h3.400l.5 2.400 1.700 1 2.300-.8 1.700 2.900-1.800 1.600v2l1.800 1.600-1.700 2.900-2.300-.8-1.700 1-.5 2.400h-3.400l-.5-2.400-1.700-1-2.300.8-1.700-2.900 1.800-1.600v-2L3.800 9l1.700-2.900 2.300.8 1.700-1z")
    val Photo = icon("photo", "M4 7a2 2 0 0 1 2-2h12a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2z", "M4.500 16.500l4.500-4.500 3.500 3.500 2.500-2.500 4.500 4", "M15.500 8.500h.01")
    val Folder = icon("folder", "M3.5 7.5a2 2 0 0 1 2-2h4l2 2.500h7a2 2 0 0 1 2 2v7a2 2 0 0 1-2 2h-13a2 2 0 0 1-2-2z")
    val File = icon("file", "M6.5 5a1.500 1.500 0 0 1 1.500-1.500h6l4 4V19a1.500 1.500 0 0 1-1.500 1.500H8A1.500 1.500 0 0 1 6.500 19z", "M13.500 3.500V8h4.500")
    val Video = icon("video", "M3.500 8a2 2 0 0 1 2-2h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2h-8a2 2 0 0 1-2-2z", "M15.500 11l5-3v8l-5-3z")
    val Lock = icon("lock", "M6 11.500a1.500 1.500 0 0 1 1.500-1.500h9a1.500 1.500 0 0 1 1.500 1.500V18a1.500 1.500 0 0 1-1.500 1.500h-9A1.500 1.500 0 0 1 6 18z", "M8.500 10V7.500a3.500 3.500 0 0 1 7 0V10")
    val Sound = icon("sound", "M4.500 9.500v5h3l4.500 4v-13l-4.500 4z", "M15.500 9.500a3.500 3.500 0 0 1 0 5", "M18 7a7 7 0 0 1 0 10")
    val Bolt = icon("bolt", "M13 3.500L5.500 13.500H11l-1 7 7.500-10H12z")
    val Phone = icon("phone", "M7.500 5a1.500 1.500 0 0 1 1.500-1.500h6A1.500 1.500 0 0 1 16.500 5v14a1.500 1.500 0 0 1-1.500 1.500H9A1.500 1.500 0 0 1 7.500 19z", "M11 17.500h2")
    val Sun = icon("sun", "M12 8a4 4 0 1 0 0 8a4 4 0 1 0 0-8z", "M12 3v1.500", "M12 19.500V21", "M3 12h1.500", "M19.500 12H21", "M5.600 5.600l1.100 1.100", "M17.300 17.300l1.100 1.100", "M5.600 18.400l1.100-1.100", "M17.300 6.700l1.100-1.100")
    val Language = icon("language", "M4 6.500h9", "M8.500 4v2.500", "M11 6.500c-.8 3.500-3 6-6.500 7.500", "M6 9.500c1.200 2 2.800 3.500 5 4.500", "M11.500 20l4-9.500 4 9.500", "M13 17h5")
    val Watch = icon("watch", "M12 7a5 5 0 1 0 0 10a5 5 0 1 0 0-10z", "M9.500 7.500L10 3.500h4l.5 4", "M9.500 16.500l.5 4h4l.5-4")
    val Update = icon("update", "M12 4v11", "M7.500 10.500L12 15l4.500-4.500", "M5 19.500h14")
    val Search = icon("search", "M11 4.5a6.5 6.5 0 1 0 0 13a6.5 6.5 0 1 0 0-13z", "M20 20l-4.4-4.4")
    val Edit = icon("edit", "M4.5 19.5h4l10-10-4-4-10 10z")
    val Close = icon("close", "M6.5 6.5l11 11", "M17.5 6.5l-11 11")
    val Wifi = icon("wifi", "M2.5 9a14 14 0 0 1 19 0", "M5.5 12.5a9.5 9.5 0 0 1 13 0", "M8.7 16a5 5 0 0 1 6.6 0", "M12 19.5h.01")
    val WifiOff = icon("wifi_off", "M2.5 9a14 14 0 0 1 19 0", "M5.5 12.5a9.5 9.5 0 0 1 13 0", "M8.7 16a5 5 0 0 1 6.6 0",
        "M12 19.5h.01", "M4 4l16 16")
}
