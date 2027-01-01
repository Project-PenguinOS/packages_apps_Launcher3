/*
 * SPDX-FileCopyrightText: The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.today

import android.Manifest
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.BatteryManager
import android.os.Bundle
import android.os.SystemClock
import android.provider.CalendarContract
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import android.util.Xml
import androidx.core.graphics.drawable.toBitmap
import com.android.internal.util.custom.OmniJawsClient
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.THREAD_POOL_EXECUTOR
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser

class TodayData(context: Context, private val changed: () -> Unit) : OmniJawsClient.OmniJawsObserver {

    class Event(val title: String, val begin: Long, val end: Long, val allDay: Boolean, val color: Int)
    class Weather(val city: String, val temp: String, val text: String, val code: Int, val high: String?, val low: String?, val icon: Drawable?)
    class Battery(val level: Int, val charging: Boolean, val kind: Int, val name: String)
    class Memory(val uri: Uri, val title: Int, val year: Int, val photo: Bitmap)
    class Song(val title: String, val artist: String, val pkg: String, val cover: Bitmap?, val playing: Boolean)
    class Quote(val symbol: String, val name: String, val market: String = "", val price: String = "–", val percent: Double? = null,
        val times: FloatArray = FloatArray(0), val prices: FloatArray = FloatArray(0), val before: Float = 0f, val time: Long = 0, val open: Boolean = false)
    class News(val source: String, val title: String, val link: String)
    class AppTime(val pkg: String, val name: String, val icon: Bitmap?, val ms: Long)
    class Screen(val total: Long, val hours: Array<LongArray>, val groups: List<Pair<Int, Long>>, val apps: List<AppTime>)

    private val app = context.applicationContext
    private val weatherClient = OmniJawsClient.get()
    private val sessions = app.getSystemService(MediaSessionManager::class.java)
    private var controller: MediaController? = null
    private var open = false
    private val lastRun = HashMap<String, Long>()
    private val watchAsked = HashMap<String, Long>()

    var events: List<Event>? = null; private set
    var weather: Weather? = null; private set
    var batteries: List<Battery> = emptyList(); private set
    var memory: Memory? = null; private set
    var song: Song? = null; private set
    var quotes: List<Quote> = emptyList(); private set
    var quotesFailed = false; private set
    var stock: String? = null
    var news: News? = null; private set
    var screen: Screen? = null; private set

    val calendarAllowed get() = app.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    private val songCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = readSong()
        override fun onPlaybackStateChanged(state: PlaybackState?) = readSong()
        override fun onSessionDestroyed() = readSong()
    }
    private val sessionListener = MediaSessionManager.OnActiveSessionsChangedListener { pick(it) }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = batteriesChanged()
    }
    private val tick = object : Runnable {
        override fun run() {
            refresh()
            MAIN_EXECUTOR.handler.postDelayed(this, TICK)
        }
    }

    private fun batteriesChanged() {
        if (!open) return
        lastRun.remove("battery")
        refresh()
    }

    fun start() {
        if (open) return
        open = true
        app.registerReceiver(batteryReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothDevice.ACTION_BATTERY_LEVEL_CHANGED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }, Context.RECEIVER_EXPORTED)
        weatherClient.addObserver(app, this)
        runCatching {
            sessions.addOnActiveSessionsChangedListener(sessionListener, null as ComponentName?)
            pick(sessions.getActiveSessions(null))
        }.onFailure { Log.w(TAG, "media", it) }
        tick.run()
    }

    fun stop() {
        if (!open) return
        open = false
        MAIN_EXECUTOR.handler.removeCallbacks(tick)
        app.unregisterReceiver(batteryReceiver)
        weatherClient.removeObserver(app, this)
        runCatching { sessions.removeOnActiveSessionsChangedListener(sessionListener) }
        controller?.unregisterCallback(songCallback)
        controller = null
    }

    fun refresh(force: Boolean = false) {
        if (force) lastRun.clear()
        val kinds = TodayPrefs.load(app).map { it.kind }.toSet()
        fun wants(vararg k: Kind) = k.any { it.name in kinds }
        if (wants(Kind.CALENDAR)) run("events", 20_000) { val e = readEvents(); { events = e } }
        if (wants(Kind.WEATHER)) run("weather", 60_000) { val w = readWeather(); { weather = w } }
        if (wants(Kind.BATTERY, Kind.STACK)) run("battery", 5_000) { val b = readBatteries(); { batteries = b } }
        if (wants(Kind.STACK)) run("memory", 3_600_000) { val m = readMemory(); { memory = m } }
        if (wants(Kind.SCREEN)) run("screen", 60_000) { val s = readScreen(); { screen = s } }
        if (wants(Kind.STOCKS)) {
            run("quotes", 60_000) {
                val q = readQuotes(quotes.associateBy { it.symbol });
                {
                    quotesFailed = q.all { it.percent == null }
                    if (quotesFailed) lastRun.remove("quotes") else quotes = q
                }
            }
            run("news", 900_000) { val n = readNews(); { if (n != null) news = n } }
        }
    }

    private fun run(name: String, every: Long, read: () -> (() -> Unit)) {
        val now = SystemClock.elapsedRealtime()
        if (now - (lastRun[name] ?: -every) < every) return
        lastRun[name] = now
        THREAD_POOL_EXECUTOR.execute {
            val set = try {
                read()
            } catch (e: Exception) {
                Log.w(TAG, name, e)
                MAIN_EXECUTOR.execute { lastRun.remove(name) }
                return@execute
            }
            MAIN_EXECUTOR.execute { set(); changed() }
        }
    }

    override fun weatherUpdated() { lastRun.remove("weather"); refresh() }
    override fun weatherError(errorReason: Int) {}

    private fun readEvents(): List<Event>? {
        if (!calendarAllowed) return null
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now()
        val from = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val to = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(uri, from)
        ContentUris.appendId(uri, to - 1)
        val columns = arrayOf(
            CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.DISPLAY_COLOR)
        val out = ArrayList<Event>()
        app.contentResolver.query(uri.build(), columns, "${CalendarContract.Instances.VISIBLE} = 1", null, "${CalendarContract.Instances.BEGIN} ASC")?.use { c ->
            while (c.moveToNext()) {
                val allDay = c.getInt(3) == 1
                if (allDay && Instant.ofEpochMilli(c.getLong(1)).atZone(ZoneId.of("UTC")).toLocalDate().isAfter(today)) continue
                if (allDay && !Instant.ofEpochMilli(c.getLong(2)).atZone(ZoneId.of("UTC")).toLocalDate().isAfter(today)) continue
                out += Event(c.getString(0).orEmpty(), c.getLong(1), c.getLong(2), allDay, c.getInt(4) or 0xFF000000.toInt())
            }
        }
        return out
    }

    private fun readWeather(): Weather? {
        if (!weatherClient.isOmniJawsEnabled(app)) return null
        weatherClient.queryWeather(app)
        val w = weatherClient.weatherInfo ?: return null
        val day = w.forecasts?.firstOrNull()
        return Weather(w.city.orEmpty(), w.temp ?: "-", w.condition.orEmpty().replaceFirstChar { it.uppercase() },
            w.conditionCode, day?.high, day?.low, weatherClient.getWeatherConditionImage(app, w.conditionCode))
    }

    private fun readBatteries(): List<Battery> {
        val out = ArrayList<Battery>()
        app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let {
            val level = it.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / it.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            out += Battery(level, it.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0, PHONE, "")
        }
        if (app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
            val connected = app.getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices?.filter { it.isConnected }.orEmpty()
            val watches = connected.filter { it.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.WEARABLE }
            val levels = if (watches.isEmpty()) emptyMap() else readGalaxyWatches()
            connected.forEach { d ->
                val name = d.alias ?: d.name.orEmpty()
                val watch = levels[d.address] ?: if (d in watches && watches.size == 1) levels.values.singleOrNull() else null
                val left = d.level(BluetoothDevice.METADATA_UNTETHERED_LEFT_BATTERY)
                val right = d.level(BluetoothDevice.METADATA_UNTETHERED_RIGHT_BATTERY)
                val case = d.level(BluetoothDevice.METADATA_UNTETHERED_CASE_BATTERY)
                if (watch != null) out += Battery(watch.first, watch.second, WATCH, name)
                else if (left != null || right != null || case != null) {
                    val buds = listOfNotNull(left, right).minOrNull()
                    val charging = (left == null || d.flag(BluetoothDevice.METADATA_UNTETHERED_LEFT_CHARGING)) &&
                        (right == null || d.flag(BluetoothDevice.METADATA_UNTETHERED_RIGHT_CHARGING))
                    if (buds != null) out += Battery(buds, charging, BUDS, name)
                    if (case != null) out += Battery(case, d.flag(BluetoothDevice.METADATA_UNTETHERED_CASE_CHARGING), CASE, name)
                } else if (d.batteryLevel >= 0) {
                    val kind = when (d.bluetoothClass?.majorDeviceClass) {
                        BluetoothClass.Device.Major.AUDIO_VIDEO -> HEADPHONES
                        BluetoothClass.Device.Major.WEARABLE -> WATCH
                        else -> OTHER
                    }
                    out += Battery(d.batteryLevel, false, kind, name)
                }
            }
        }
        return out.sortedBy { ORDER.indexOf(it.kind) }.take(4)
    }

    private fun BluetoothDevice.text(key: Int) = runCatching { getMetadata(key)?.decodeToString() }.getOrNull()
    private fun BluetoothDevice.level(key: Int) = text(key)?.toIntOrNull()?.takeIf { it in 0..100 }
    private fun BluetoothDevice.flag(key: Int) = text(key).toBoolean()

    /** Level and charging by Bluetooth address. Galaxy watches only report them through their own app. */
    private fun readGalaxyWatches(): Map<String, Pair<Int, Boolean>> {
        if (app.checkSelfPermission(GALAXY_WATCH) != PackageManager.PERMISSION_GRANTED) return emptyMap()
        val out = HashMap<String, Pair<Int, Boolean>>()
        app.packageManager.queryIntentContentProviders(Intent(GALAXY_WATCH), 0).forEach { found ->
            val authority = found.providerInfo.authority.substringBefore(';')
            val uri = Uri.parse("content://$authority")
            runCatching {
                var fresh = false
                app.contentResolver.query(uri, null, null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val level = c.getInt(c.getColumnIndexOrThrow("Level"))
                        val status = c.getInt(c.getColumnIndexOrThrow("Status"))
                        if (level !in 0..100) continue
                        out[c.getString(c.getColumnIndexOrThrow("_btAddress")).uppercase()] = level to
                            (status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL)
                        fresh = fresh || System.currentTimeMillis() - c.getLong(c.getColumnIndexOrThrow("Time")) < WATCH_AGE
                    }
                }
                val now = SystemClock.elapsedRealtime()
                if (!fresh && now - (watchAsked[authority] ?: -WATCH_AGE) >= WATCH_AGE) {
                    watchAsked[authority] = now
                    app.contentResolver.call(uri, "refresh_info", null, null)
                    MAIN_EXECUTOR.handler.postDelayed(::batteriesChanged, 3_000)
                }
            }.onFailure { Log.w(TAG, authority, it) }
        }
        return out
    }

    private fun readMemory(): Memory? {
        val groups = HashMap<Pair<Int, Int>, ArrayList<Long>>()
        val columns = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DATE_TAKEN)
        val query = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.Images.Media.RELATIVE_PATH} LIKE 'DCIM/%' AND ${MediaStore.Images.Media.RELATIVE_PATH} NOT LIKE '%Screenshot%' AND ${MediaStore.Images.Media.DATE_TAKEN} > 0")
            putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "${MediaStore.Images.Media.DATE_TAKEN} DESC")
            putInt(ContentResolver.QUERY_ARG_LIMIT, 5000)
        }
        app.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, columns, query, null)?.use { c ->
            while (c.moveToNext()) {
                val day = Instant.ofEpochMilli(c.getLong(1)).atZone(ZoneId.systemDefault()).toLocalDate()
                val season = day.monthValue % 12 / 3
                val year = if (day.monthValue == 12) day.year + 1 else day.year
                groups.getOrPut(year to season) { ArrayList() } += c.getLong(0)
            }
        }
        if (groups.isEmpty()) return null
        val day = LocalDate.now().toEpochDay()
        val keys = groups.keys.sortedWith(compareBy({ it.first }, { it.second }))
        val key = keys[Math.floorMod(day, keys.size.toLong()).toInt()]
        val ids = groups.getValue(key)
        val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ids[Math.floorMod(day * 31, ids.size.toLong()).toInt()])
        return Memory(uri, key.second, minOf(key.first, LocalDate.now().year), app.contentResolver.loadThumbnail(uri, Size(1100, 1100), null))
    }

    private fun pick(all: List<MediaController>?) {
        if (!open) return
        val next = all?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: all?.firstOrNull { it.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE) != null }
        if (next?.sessionToken != controller?.sessionToken) {
            controller?.unregisterCallback(songCallback)
            controller = next
            next?.registerCallback(songCallback)
        }
        readSong()
    }

    private fun readSong() {
        val c = controller
        val m = c?.metadata
        val title = m?.getString(MediaMetadata.METADATA_KEY_TITLE)
        if (c == null || title.isNullOrEmpty()) {
            if (song == null) loadSong() else song?.let { song = Song(it.title, it.artist, it.pkg, it.cover, false); changed() }
            return
        }
        val cover = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: m.getBitmap(MediaMetadata.METADATA_KEY_ART) ?: m.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        val artist = m.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: m.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST).orEmpty()
        val before = song
        val now = Song(title, artist, c.packageName, cover, c.playbackState?.state == PlaybackState.STATE_PLAYING)
        song = now
        changed()
        if (before?.title != now.title || before.artist != now.artist || (before.cover == null) != (cover == null)) keepSong(now)
    }

    private val songFile get() = File(app.filesDir, "today_song.json")
    private val coverFile get() = File(app.filesDir, "today_song.webp")

    private fun keepSong(s: Song) = THREAD_POOL_EXECUTOR.execute {
        runCatching {
            songFile.writeText(JSONObject().put("title", s.title).put("artist", s.artist).put("pkg", s.pkg).toString())
            if (s.cover == null) coverFile.delete()
            else coverFile.outputStream().use { s.cover.compress(Bitmap.CompressFormat.WEBP_LOSSY, 85, it) }
        }
    }

    private fun loadSong() = THREAD_POOL_EXECUTOR.execute {
        val s = runCatching {
            val o = JSONObject(songFile.readText())
            Song(o.getString("title"), o.getString("artist"), o.getString("pkg"), android.graphics.BitmapFactory.decodeFile(coverFile.path), false)
        }.getOrNull() ?: return@execute
        MAIN_EXECUTOR.execute { if (song == null) { song = s; changed() } }
    }

    fun playOrPause() {
        val c = controller
        if (c != null) {
            if (c.playbackState?.state == PlaybackState.STATE_PLAYING) c.transportControls.pause() else c.transportControls.play()
        } else {
            song?.let { openApp(it.pkg) }
        }
    }

    fun openApp(pkg: String) {
        app.packageManager.getLaunchIntentForPackage(pkg)?.let { runCatching { app.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
    }

    private fun fetch(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 8000
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) Mobile")
        try {
            if (c.responseCode != 200) throw java.io.IOException("${c.responseCode} from ${c.url.host}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    private fun readQuotes(before: Map<String, Quote>): List<Quote> = TodayPrefs.symbols(app).map { symbol ->
        runCatching { readQuote(symbol) }.onFailure { Log.w(TAG, "quote $symbol", it) }.getOrNull()
            ?: before[symbol] ?: Quote(symbol, nameOf(symbol))
    }

    private fun nameOf(symbol: String) = NAMES[symbol] ?: symbol.removePrefix("^").substringBefore('.')

    private fun readQuote(symbol: String): Quote {
        val result = JSONObject(fetch("https://query1.finance.yahoo.com/v8/finance/chart/${URLEncoder.encode(symbol, "UTF-8")}?range=1d&interval=5m"))
            .getJSONObject("chart").getJSONArray("result").getJSONObject(0)
        val meta = result.getJSONObject("meta")
        val price = meta.getDouble("regularMarketPrice")
        val before = meta.optDouble("previousClose", meta.optDouble("chartPreviousClose", price))
        val hours = meta.optJSONObject("currentTradingPeriod")?.optJSONObject("regular")
        val start = hours?.optLong("start") ?: 0
        val end = hours?.optLong("end") ?: 0
        val stamps = result.optJSONArray("timestamp") ?: JSONArray()
        val closes = result.optJSONObject("indicators")?.optJSONArray("quote")?.optJSONObject(0)?.optJSONArray("close") ?: JSONArray()
        val points = (0 until minOf(stamps.length(), closes.length())).filter { !closes.isNull(it) }
        val first = if (stamps.length() > 0) stamps.getLong(0) else 0
        val length = maxOf(end - start, if (points.isEmpty()) 1 else stamps.getLong(points.last()) - first, 1)
        val format = NumberFormat.getNumberInstance().apply {
            minimumFractionDigits = if (price >= 1000) 0 else 2
            maximumFractionDigits = minimumFractionDigits
        }
        return Quote(symbol, nameOf(symbol), meta.optString("fullExchangeName"), format.format(price),
            if (before > 0) (price - before) / before * 100 else 0.0,
            FloatArray(points.size) { (stamps.getLong(points[it]) - first).toFloat() / length },
            FloatArray(points.size) { closes.getDouble(points[it]).toFloat() },
            before.toFloat(), meta.optLong("regularMarketTime") * 1000, System.currentTimeMillis() / 1000 in start until end)
    }

    private fun readNews(): News? {
        val l = Locale.getDefault()
        val country = if (l.language == "en") TodayPrefs.country(app) else l.country.ifEmpty { "US" }
        val text = fetch("https://news.google.com/rss/headlines/section/topic/BUSINESS?hl=${l.language}-$country&gl=$country&ceid=$country:${l.language}")
        val p = Xml.newPullParser()
        p.setInput(text.reader())
        var inItem = false
        var title = ""
        var link = ""
        var source = ""
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            if (p.eventType == XmlPullParser.START_TAG) {
                when (p.name) {
                    "item" -> inItem = true
                    "title" -> if (inItem) title = p.nextText()
                    "link" -> if (inItem) link = p.nextText()
                    "source" -> if (inItem) source = p.nextText()
                }
            } else if (p.eventType == XmlPullParser.END_TAG && p.name == "item") {
                return News(source.removeSuffix(".com"), title.removeSuffix(" - $source"), link)
            }
        }
        return null
    }

    private fun readScreen(): Screen {
        val zone = ZoneId.systemDefault()
        val start = LocalDate.now().atStartOfDay(zone).toInstant().toEpochMilli()
        val now = System.currentTimeMillis()
        val pm = app.packageManager
        val homes = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0).map { it.activityInfo.packageName }.toSet() + "com.android.systemui"
        val perApp = HashMap<String, LongArray>()
        var current: String? = null
        var since = start
        fun close(at: Long) {
            val pkg = current ?: return
            current = null
            if (pkg in homes) return
            val hours = perApp.getOrPut(pkg) { LongArray(24) }
            var t = since.coerceAtLeast(start)
            while (t < at) {
                val hour = ((t - start) / HOUR).toInt().coerceAtMost(23)
                val end = minOf(at, if (hour == 23) at else start + (hour + 1) * HOUR)
                hours[hour] += end - t
                t = end
            }
        }
        val events = app.getSystemService(UsageStatsManager::class.java).queryEvents(start - 6 * HOUR, now)
        val e = UsageEvents.Event()
        var activity: String? = null
        while (events != null && events.hasNextEvent()) {
            events.getNextEvent(e)
            when (e.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> {
                    if (current != e.packageName) { close(e.timeStamp); current = e.packageName; since = e.timeStamp }
                    activity = e.className
                }
                UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED ->
                    if (current == e.packageName && activity == e.className) close(e.timeStamp)
                UsageEvents.Event.SCREEN_NON_INTERACTIVE, UsageEvents.Event.KEYGUARD_SHOWN, UsageEvents.Event.DEVICE_SHUTDOWN -> close(e.timeStamp)
            }
        }
        close(now)

        val group = HashMap<String, Int>()
        perApp.keys.forEach { group[it] = groupOf(pm, it) }
        val groups = perApp.entries.groupBy({ group.getValue(it.key) }, { it.value.sum() }).mapValues { it.value.sum() }
            .filter { it.key != OTHER_GROUP && it.value >= 60_000 }.entries.sortedByDescending { it.value }.take(3).map { it.key to it.value }
        val hours = Array(24) { h ->
            LongArray(4).also { out ->
                perApp.forEach { (pkg, ms) ->
                    val i = groups.indexOfFirst { it.first == group[pkg] }
                    out[if (i < 0) 3 else i] += ms[h]
                }
            }
        }
        val apps = perApp.entries.map { it.key to it.value.sum() }.filter { it.second >= 60_000 }.sortedByDescending { it.second }
            .mapNotNull { (pkg, ms) -> runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()?.let { AppTime(pkg, it.loadLabel(pm).toString(), runCatching { it.loadIcon(pm).toBitmap(128, 128) }.getOrNull(), ms) } }
            .take(6)
        return Screen(perApp.values.sumOf { it.sum() }, hours, groups, apps)
    }

    private fun groupOf(pm: PackageManager, pkg: String): Int {
        GROUPS.forEach { (part, group) -> if (pkg.contains(part)) return group }
        val info = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull() ?: return OTHER_GROUP
        return when (info.category) {
            ApplicationInfo.CATEGORY_GAME -> 3
            ApplicationInfo.CATEGORY_AUDIO, ApplicationInfo.CATEGORY_VIDEO -> 4
            ApplicationInfo.CATEGORY_IMAGE -> 5
            ApplicationInfo.CATEGORY_SOCIAL -> 1
            ApplicationInfo.CATEGORY_NEWS -> 6
            ApplicationInfo.CATEGORY_MAPS -> 7
            ApplicationInfo.CATEGORY_PRODUCTIVITY -> 0
            ApplicationInfo.CATEGORY_ACCESSIBILITY -> 2
            else -> if (info.isSystemApp) 2 else OTHER_GROUP
        }
    }

    companion object {
        private const val TAG = "TodayPage"
        private const val HOUR = 3_600_000L
        const val PHONE = 0
        const val HEADPHONES = 1
        const val WATCH = 2
        const val OTHER = 3
        const val BUDS = 4
        const val CASE = 5
        private val ORDER = intArrayOf(PHONE, WATCH, BUDS, CASE, HEADPHONES, OTHER)
        private const val TICK = 30_000L
        private const val WATCH_AGE = 300_000L
        private const val GALAXY_WATCH = "com.samsung.android.companionservice.BATTERY_INFO_PROVIDER"
        private const val OTHER_GROUP = -1
        private val NAMES = mapOf("^DJI" to "Dow Jones", "^GSPC" to "S&P 500", "^IXIC" to "NASDAQ", "^NSEI" to "NIFTY 50", "^BSESN" to "SENSEX", "^NSEBANK" to "Bank Nifty", "^FTSE" to "FTSE 100", "^N225" to "Nikkei")
        private val GROUPS = listOf(
            "instagram" to 1, "whatsapp" to 1, "telegram" to 1, "facebook" to 1, "twitter" to 1, "snapchat" to 1, "discord" to 1, "reddit" to 1, "messaging" to 1, "dialer" to 1,
            "anthropic" to 0, "openai" to 0, "linkedin" to 0, "apps.docs" to 0, "android.gm" to 0, "calendar" to 0, "slack" to 0, "bank" to 0,
            "chrome" to 2, "browser" to 2, "settings" to 2, "calculator" to 2, "vending" to 2,
            "youtube" to 4, "netflix" to 4, "spotify" to 4, "hotstar" to 4, "camera" to 5, "photos" to 5)
    }
}
