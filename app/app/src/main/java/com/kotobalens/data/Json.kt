package com.kotobalens.data

import org.json.JSONObject

/**
 * A text field of something the AI (or another program) wrote. An explicit null counts as missing: Android's own
 * optString gives the word "null" for it, which would then be shown, spoken or saved.
 */
fun JSONObject.str(key: String, other: String = ""): String = if (isNull(key)) other else optString(key, other)
