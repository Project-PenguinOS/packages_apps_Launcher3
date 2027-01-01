/*
 * SPDX-FileCopyrightText: The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.today

import android.content.Context
import android.telephony.TelephonyManager
import com.android.launcher3.LauncherPrefs
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

object TodayPrefs {
    const val KEY = "pref_today_page"
    private const val FILE = "today"
    private const val LAYOUT = "layout"
    private const val SYMBOLS = "symbols"
    private const val DEFAULT_SYMBOLS = "^DJI,^GSPC,^IXIC,AAPL,MSFT,NVDA"
    private val LOCAL_SYMBOLS = mapOf("IN" to "^NSEI,^BSESN,^NSEBANK,RELIANCE.NS,TCS.NS,HDFCBANK.NS")

    data class Item(val kind: String, val widgetId: Int = 0, val span: Span = Span.SMALL)

    const val WIDGET = "WIDGET"

    @JvmStatic fun isOn(context: Context) = LauncherPrefs.getPrefs(context).getBoolean(KEY, false)

    private fun prefs(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun load(context: Context): MutableList<Item> {
        val saved = prefs(context).getString(LAYOUT, null)
            ?: return Kind.entries.filter { it.byDefault }.mapTo(ArrayList()) { Item(it.name, span = it.span) }
        val out = ArrayList<Item>()
        runCatching {
            val all = JSONArray(saved)
            for (i in 0 until all.length()) {
                val o = all.getJSONObject(i)
                val kind = o.getString("kind")
                if (kind == WIDGET) {
                    out += Item(kind, o.getInt("id"), Span.valueOf(o.getString("span")))
                } else {
                    Kind.entries.firstOrNull { it.name == kind }?.let { out += Item(kind, span = it.span) }
                }
            }
        }
        return out
    }

    fun save(context: Context, items: List<Item>) {
        val all = JSONArray()
        items.forEach { all.put(JSONObject().put("kind", it.kind).put("id", it.widgetId).put("span", it.span.name)) }
        prefs(context).edit().putString(LAYOUT, all.toString()).apply()
    }

    fun symbols(context: Context): List<String> =
        (prefs(context).getString(SYMBOLS, null) ?: LOCAL_SYMBOLS[country(context)] ?: DEFAULT_SYMBOLS)
            .split(',').map { it.trim() }.filter { it.isNotEmpty() }.take(6)

    fun setSymbols(context: Context, value: String) =
        prefs(context).edit().putString(SYMBOLS, value.uppercase().takeIf { it.any(Char::isLetterOrDigit) }).apply()

    /** Where the phone is, or else the country of its language. */
    fun country(context: Context): String =
        context.getSystemService(TelephonyManager::class.java)?.networkCountryIso?.uppercase()?.ifEmpty { null }
            ?: Locale.getDefault().country.ifEmpty { "US" }
}
