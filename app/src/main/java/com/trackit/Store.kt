package com.trackit

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

data class Category(
    val name: String, val keywords: String, val budget: Double = 0.0,
    val period: String = "MONTHLY", val startDay: Int = 1, val periodStart: Long = 0L
)
data class Txn(val id: String, val amount: Double, val merchant: String, val category: String, val time: Long, val income: Boolean = false, val counted: Boolean = true, val later: Boolean = false, val planId: String = "", val split: String = "", val billPay: Boolean = false, val note: String = "", val reimb: Boolean = false)
data class Tpl(val id: String, val name: String, val amount: Double, val due: Int, val catName: String = "", val debtId: String = "", val reimb: Boolean = false, val who: String = "")
data class Debt(val id: String, val name: String, val total: Double, val balance: Double, val monthly: Double, val due: Int, val firstDue: Long = 0L, val months: Int = 0, val group: String = "")
data class DebtLog(val debtId: String, val itemId: String, val time: Long, val amount: Double)
data class Item(val id: String, val name: String, val amount: Double, val due: Int, val paid: Boolean = false, val txnId: String = "", val catName: String = "", val debtId: String = "", val paidPart: Double = 0.0, val reimb: Boolean = false, val who: String = "", val recv: Double = 0.0)
data class Rcv(val itemId: String, val txnId: String, val amount: Double)
data class Link(val txnId: String, val itemId: String, val amount: Double)
data class Cycle(val start: Long, val salary: Double, val next: Long = 0L, val carry: Double = 0.0)
data class CSnap(val id: String, val start: Long, val end: Long, val salary: Double, val committed: Double, val spent: Double, val income: Double = 0.0, val carryIn: Double = 0.0, val carryOut: Double = 0.0)
data class Rule(val id: String, val pkg: String, val keyword: String, val mode: String)
data class Ign(val time: Long, val pkg: String, val text: String)
data class Snap(val id: String, val category: String, val start: Long, val end: Long, val budget: Double, val spent: Double)

object Store {
    val cats = mutableStateListOf<Category>()
    val txns = mutableStateListOf<Txn>()
    val snaps = mutableStateListOf<Snap>()
    val tpls = mutableStateListOf<Tpl>()
    val items = mutableStateListOf<Item>()
    val csnaps = mutableStateListOf<CSnap>()
    val debts = mutableStateListOf<Debt>()
    val dlogs = mutableStateListOf<DebtLog>()
    val links = mutableStateListOf<Link>()
    val rcvs = mutableStateListOf<Rcv>()
    val cycle = mutableStateOf<Cycle?>(null)
    private var ready = false
    private lateinit var ctx: Context
    private fun sp() = ctx.getSharedPreferences("trackit", Context.MODE_PRIVATE)

    private val mem = HashMap<String, HashMap<String, Int>>()
    val openId = mutableStateOf<String?>(null)
    val theme = mutableStateOf("SYSTEM")
    val hideBal = mutableStateOf(false)
    val lang = mutableStateOf("")
    val onboarded = mutableStateOf(true)
    fun setLang(v: String) { lang.value = v; sp().edit().putString("lang", v).apply() }
    fun finishOnboarding() { onboarded.value = true; sp().edit().putBoolean("onb", true).apply() }
    private fun autoFile() = java.io.File(ctx.filesDir, "auto-backup.json")
    private fun autoPreviousFile() = java.io.File(ctx.filesDir, "auto-backup.json.prev")

    @Synchronized fun saveAutoBackup(): Boolean {
        val target = autoFile()
        val temp = java.io.File(ctx.filesDir, "auto-backup.json.tmp")
        val previous = autoPreviousFile()
        return try {
            val backupJson = backup()
            require(validatedBackup(backupJson) != null) {
                "Generated safety copy failed validation"
            }
            if (temp.exists()) temp.delete()
            java.io.FileOutputStream(temp).use { stream ->
                stream.write(backupJson.toByteArray(Charsets.UTF_8))
                stream.fd.sync()
            }
            if (target.exists()) {
                if (previous.exists() && !previous.delete()) {
                    throw IllegalStateException("Could not replace previous safety copy")
                }
                if (!target.renameTo(previous)) {
                    throw IllegalStateException("Could not preserve previous safety copy")
                }
            }
            if (!temp.renameTo(target)) {
                if (previous.exists()) previous.renameTo(target)
                throw IllegalStateException("Could not finalize safety copy")
            }
            if (previous.exists()) previous.delete()
            true
        } catch (_: Exception) {
            if (temp.exists()) temp.delete()
            if (!target.exists() && previous.exists()) previous.renameTo(target)
            false
        }
    }

    fun hasAutoBackup(): Boolean = ready && (autoFile().exists() || autoPreviousFile().exists())

    fun restoreAutoBackup(): Boolean {
        val candidates = listOf(autoFile(), autoPreviousFile()).filter { it.exists() }
        for (source in candidates) {
            val restored = runCatching {
                val json = source.readText(Charsets.UTF_8)
                require(validatedBackup(json) != null) { "Invalid safety copy" }
                restore(json)
            }.isSuccess
            if (restored) return true
        }
        return false
    }

    private fun validatedBackup(json: String): JSONObject? = runCatching {
        val root = JSONObject(json)
        require(root.optString("app") == "TrackIt") { "Not a TrackIt backup" }

        fun text(obj: JSONObject, key: String) {
            val value = obj.opt(key)
            require(value is String && value.isNotBlank()) { "Invalid $key" }
        }
        fun number(obj: JSONObject, key: String, minimum: Double? = null): Double {
            val value = obj.opt(key)
            require(value is Number) { "Invalid $key" }
            val result = value.toDouble()
            require(result.isFinite()) { "Invalid $key" }
            if (minimum != null) require(result >= minimum) { "Invalid $key" }
            return result
        }
        fun optionalNumber(obj: JSONObject, key: String, minimum: Double? = null) {
            if (obj.has(key) && !obj.isNull(key)) number(obj, key, minimum)
        }
        fun array(name: String, required: Boolean = false): JSONArray {
            val value = root.opt(name)
            if (value == null) {
                require(!required) { "Missing $name" }
                return JSONArray()
            }
            require(value is JSONArray) { "Invalid $name" }
            return value
        }
        fun records(name: String, required: Boolean = false, check: (JSONObject) -> Unit) {
            val values = array(name, required)
            for (i in 0 until values.length()) {
                val item = values.opt(i)
                require(item is JSONObject) { "Invalid $name record" }
                check(item)
            }
        }

        records("cats", true) { item ->
            text(item, "n")
            require(item.opt("k") is String) { "Invalid category keywords" }
            optionalNumber(item, "b", 0.0)
            require(item.optString("p", "MONTHLY") in setOf("DAILY", "WEEKLY", "MONTHLY", "YEARLY", "CYCLE"))
            require(item.optInt("d", 1) in 1..31)
            optionalNumber(item, "s", 0.0)
        }
        val transactionIds = HashSet<String>()
        records("txns", true) { item ->
            text(item, "i")
            require(transactionIds.add(item.getString("i"))) { "Duplicate transaction ID" }
            require(item.opt("m") is String) { "Invalid merchant" }
            text(item, "c")
            number(item, "a", 0.0); number(item, "t")
            item.optString("sp", "").takeIf { it.isNotBlank() }?.let { split ->
                val parts = JSONArray(split)
                for (j in 0 until parts.length()) {
                    val part = parts.getJSONArray(j)
                    require(part.length() == 2 && part.get(0) is String)
                    require(part.get(1) is Number && part.getDouble(1).isFinite() && part.getDouble(1) >= 0.0)
                }
            }
        }
        records("snaps") { item ->
            text(item, "i"); text(item, "c")
            number(item, "s"); number(item, "e")
            number(item, "b", 0.0); number(item, "a", 0.0)
        }
        records("tpl") { item ->
            text(item, "i"); text(item, "n")
            number(item, "a", 0.0); require(item.optInt("d", -1) in 0..31)
        }
        records("items") { item ->
            text(item, "i"); text(item, "n")
            number(item, "a", 0.0); require(item.optInt("d", -1) in 0..31)
            optionalNumber(item, "pp", 0.0); optionalNumber(item, "rc", 0.0)
        }
        records("csnaps") { item ->
            text(item, "i")
            number(item, "s"); number(item, "e")
            number(item, "y", 0.0); number(item, "c", 0.0); number(item, "x", 0.0)
            optionalNumber(item, "n", 0.0); optionalNumber(item, "ci", 0.0); optionalNumber(item, "co", 0.0)
        }
        records("debts") { item ->
            text(item, "i"); text(item, "n")
            number(item, "t", 0.0); number(item, "b", 0.0); number(item, "m", 0.0)
            require(item.optInt("d", -1) in 0..31)
            optionalNumber(item, "f", 0.0); require(item.optInt("k", 0) >= 0)
        }
        records("dlogs") { item ->
            text(item, "d"); text(item, "i")
            number(item, "t"); number(item, "a", 0.0)
        }
        records("links") { item ->
            text(item, "t"); text(item, "i"); number(item, "a", 0.0)
        }
        records("rcvs") { item ->
            text(item, "i"); text(item, "t"); number(item, "a", 0.0)
        }

        val memory = root.opt("mem")
        if (memory != null) {
            require(memory is JSONObject)
            val keys = memory.keys()
            while (keys.hasNext()) {
                val merchant = memory.getJSONObject(keys.next())
                val categories = merchant.keys()
                while (categories.hasNext()) {
                    val weight = merchant.get(categories.next())
                    require(weight is Number && weight.toDouble().isFinite() &&
                        weight.toDouble() >= 0.0 && weight.toDouble() % 1.0 == 0.0)
                }
            }
        }

        records("rules") { item ->
            text(item, "i"); text(item, "k")
            val mode = item.optString("m")
            require(mode == "IGNORE" || mode == "ONLY")
            require(item.opt("p") is String)
        }

        val cycleValue = root.opt("cyc")
        require(cycleValue == null || cycleValue is String) { "Invalid cycle" }
        val cycleText = cycleValue as? String ?: ""
        if (cycleText.isNotBlank()) {
            val cycle = JSONObject(cycleText)
            number(cycle, "s"); number(cycle, "y", 0.0)
            optionalNumber(cycle, "x", 0.0); optionalNumber(cycle, "c", 0.0)
        }
        root
    }.getOrNull()

    fun summarize(json: String): String? {
        val backup = validatedBackup(json) ?: return null
        val n = backup.getJSONArray("txns").length()
        val c = backup.getJSONArray("cats").length()
        return if (isMs()) "$n pembayaran, $c kategori." else "$n payments, $c categories."
    }
    val bOrder = mutableStateListOf("donut", "compare", "trend", "cats")
    val bHidden = mutableStateListOf<String>()
    val cmpPeriod = mutableStateOf("M")
    val cmpCats = mutableStateListOf<String>()
    private val allMods = listOf("donut", "compare", "trend", "cats")
    val rules = mutableStateListOf<Rule>()
    val ignored = mutableStateListOf<Ign>()
    val seen = mutableStateListOf<String>()
    val remindOn = mutableStateOf(true)
    fun setRemind(v: Boolean) { remindOn.value = v; sp().edit().putBoolean("remind", v).apply() }
    var lastPing: String? = null
    fun setHide(v: Boolean) { hideBal.value = v; sp().edit().putBoolean("hide", v).apply() }
    private fun cancelPing() { ctx.getSystemService(NotificationManager::class.java).cancel(1001); lastPing = null }
    fun setTheme(v: String) { theme.value = v; sp().edit().putString("theme", v).apply() }

    @Synchronized fun init(c: Context) {
        if (ready) return
        ctx = c.applicationContext
        theme.value = sp().getString("theme", "SYSTEM") ?: "SYSTEM"
        hideBal.value = sp().getBoolean("hide", false)
        loadRules()
        remindOn.value = sp().getBoolean("remind", true)
        lang.value = sp().getString("lang", "") ?: ""
        onboarded.value = sp().getBoolean("onb", sp().contains("cats"))
        loadUi()
        load()
        ready = true
        rollover()
        txns.filter { t -> t.category == "Uncategorized" && links.any { it.txnId == t.id } }.map { it.id }.forEach { applyLinkSplit(it) }
    }

    private fun load() {
        cats.clear(); txns.clear(); snaps.clear(); tpls.clear(); items.clear(); csnaps.clear(); debts.clear(); dlogs.clear(); links.clear(); rcvs.clear()
        val s = sp()
        JSONArray(s.getString("cats", "[]")).let { a ->
            for (i in 0 until a.length()) a.getJSONObject(i).let {
                cats.add(Category(it.getString("n"), it.getString("k"), it.optDouble("b", 0.0),
                    it.optString("p", "MONTHLY"), it.optInt("d", 1), it.optLong("s", 0L)))
            }
        }
        if (cats.isEmpty()) cats.addAll(listOf(
            Category("Food", "mcdonald,kfc,starbucks,restaurant,cafe,grab food,foodpanda"),
            Category("Transport", "grab,petrol,petronas,shell,touch n go,tng,parking"),
            Category("Shopping", "shopee,lazada,mydin,aeon,giant,tesco,99 speedmart"),
            Category("Bills", "tnb,unifi,maxis,celcom,digi,water")))
        JSONArray(s.getString("txns", "[]")).let { a ->
            for (i in 0 until a.length()) a.getJSONObject(i).let {
                txns.add(Txn(it.getString("i"), it.getDouble("a"), it.getString("m"), it.getString("c"), it.getLong("t"), it.optBoolean("n", false), it.optBoolean("k", true), it.optBoolean("l", false), it.optString("pl", ""), it.optString("sp", ""), it.optBoolean("bp", false), it.optString("nt", ""), it.optBoolean("rb", false)))
            }
        }
        JSONArray(s.getString("snaps", "[]")).let { a ->
            for (i in 0 until a.length()) a.getJSONObject(i).let {
                snaps.add(Snap(it.getString("i"), it.getString("c"), it.getLong("s"), it.getLong("e"), it.getDouble("b"), it.getDouble("a")))
            }
        }
        JSONArray(s.getString("tpl", "[]")).let { a ->
            for (i in 0 until a.length()) a.getJSONObject(i).let { tpls.add(Tpl(it.getString("i"), it.getString("n"), it.getDouble("a"), it.getInt("d"), it.optString("g", ""), it.optString("b", ""), it.optBoolean("rb", false), it.optString("wh", ""))) }
        }
        JSONArray(s.getString("items", "[]")).let { a ->
            for (i in 0 until a.length()) a.getJSONObject(i).let { items.add(Item(it.getString("i"), it.getString("n"), it.getDouble("a"), it.getInt("d"), it.optBoolean("p", false), it.optString("t", ""), it.optString("g", ""), it.optString("b", ""), it.optDouble("pp", 0.0), it.optBoolean("rb", false), it.optString("wh", ""), it.optDouble("rc", 0.0))) }
        }
        JSONArray(s.getString("csnaps", "[]")).let { a ->
            for (i in 0 until a.length()) a.getJSONObject(i).let { csnaps.add(CSnap(it.getString("i"), it.getLong("s"), it.getLong("e"), it.getDouble("y"), it.getDouble("c"), it.getDouble("x"), it.optDouble("n", 0.0), it.optDouble("ci", 0.0), it.optDouble("co", 0.0))) }
        }
        JSONArray(s.getString("debts", "[]")).let { a ->
            for (i in 0 until a.length()) a.getJSONObject(i).let { debts.add(Debt(it.getString("i"), it.getString("n"), it.getDouble("t"), it.getDouble("b"), it.getDouble("m"), it.getInt("d"), it.optLong("f", 0L), it.optInt("k", 0), it.optString("g", ""))) }
        }
        JSONArray(s.getString("dlogs", "[]")).let { a ->
            for (i in 0 until a.length()) a.getJSONObject(i).let { dlogs.add(DebtLog(it.getString("d"), it.getString("i"), it.getLong("t"), it.getDouble("a"))) }
        }
        mem.clear()
        JSONObject(s.getString("mem", "{}") ?: "{}").let { o -> o.keys().forEach { k -> val c = o.getJSONObject(k); val mm = HashMap<String, Int>(); c.keys().forEach { cc -> mm[cc] = c.getInt(cc) }; mem[k] = mm } }
        if (mem.isEmpty()) txns.filter { !it.income }.forEach { learnMerchant(it.merchant, it.category, 1, false) }
        for (i in debts.indices) if (debts[i].months > 0 && debts[i].group.isBlank()) debts[i] = debts[i].copy(group = "SPayLater")
        JSONArray(s.getString("links", "[]")).let { a -> for (i in 0 until a.length()) a.getJSONObject(i).let { links.add(Link(it.getString("t"), it.getString("i"), it.getDouble("a"))) } }
        JSONArray(s.getString("rcvs", "[]")).let { a -> for (i in 0 until a.length()) a.getJSONObject(i).let { rcvs.add(Rcv(it.getString("i"), it.getString("t"), it.getDouble("a"))) } }
        val pids = debts.filter { it.months > 0 }.map { it.id }
        if (pids.isNotEmpty()) {
            items.removeAll { it.id in pids }; tpls.removeAll { it.id in pids }
            for (i in dlogs.indices) if (dlogs[i].debtId in pids && dlogs[i].itemId in pids) dlogs[i] = dlogs[i].copy(itemId = "bill")
        }
        val cy = s.getString("cyc", "") ?: ""
        cycle.value = if (cy.isBlank()) null else JSONObject(cy).let { Cycle(it.getLong("s"), it.getDouble("y"), it.optLong("x", 0L), it.optDouble("c", 0.0)) }
    }

    fun backup(): String {
        val s = sp()
        return JSONObject().put("app", "TrackIt").put("cats", JSONArray(s.getString("cats", "[]")))
            .put("txns", JSONArray(s.getString("txns", "[]"))).put("snaps", JSONArray(s.getString("snaps", "[]")))
            .put("tpl", JSONArray(s.getString("tpl", "[]"))).put("items", JSONArray(s.getString("items", "[]")))
            .put("csnaps", JSONArray(s.getString("csnaps", "[]"))).put("cyc", s.getString("cyc", "")).put("debts", JSONArray(s.getString("debts", "[]"))).put("dlogs", JSONArray(s.getString("dlogs", "[]"))).put("mem", JSONObject(s.getString("mem", "{}"))).put("rules", JSONArray(s.getString("rules", "[]"))).put("links", JSONArray(s.getString("links", "[]"))).put("rcvs", JSONArray(s.getString("rcvs", "[]"))).toString()
    }

    fun restore(json: String) {
        val backup = validatedBackup(json)
            ?: throw IllegalArgumentException("Invalid or damaged TrackIt backup")

        val preferences = sp()
        val keys = listOf(
            "cats", "txns", "snaps", "tpl", "items", "csnaps", "cyc",
            "debts", "dlogs", "mem", "rules", "links", "rcvs"
        )
        val previousValues = keys.associateWith { preferences.getString(it, null) }

        val editor = preferences.edit()
            .putString("cats", backup.getJSONArray("cats").toString())
            .putString("txns", backup.getJSONArray("txns").toString())
            .putString("snaps", (backup.optJSONArray("snaps") ?: JSONArray()).toString())
            .putString("tpl", (backup.optJSONArray("tpl") ?: JSONArray()).toString())
            .putString("items", (backup.optJSONArray("items") ?: JSONArray()).toString())
            .putString("csnaps", (backup.optJSONArray("csnaps") ?: JSONArray()).toString())
            .putString("cyc", backup.optString("cyc", ""))
            .putString("debts", (backup.optJSONArray("debts") ?: JSONArray()).toString())
            .putString("dlogs", (backup.optJSONArray("dlogs") ?: JSONArray()).toString())
            .putString("mem", (backup.optJSONObject("mem") ?: JSONObject()).toString())
            .putString("rules", (backup.optJSONArray("rules")
                ?: JSONArray(preferences.getString("rules", "[]"))).toString())
            .putString("links", (backup.optJSONArray("links") ?: JSONArray()).toString())
            .putString("rcvs", (backup.optJSONArray("rcvs") ?: JSONArray()).toString())

        if (!editor.commit()) throw IllegalStateException("Could not save restored data")

        try {
            load()
            rollover()
            loadRules()
        } catch (failure: Exception) {
            val rollback = preferences.edit()
            previousValues.forEach { (key, value) ->
                if (value == null) rollback.remove(key) else rollback.putString(key, value)
            }
            if (!rollback.commit()) {
                throw IllegalStateException("Restore failed and previous data could not be rolled back", failure)
            }
            runCatching { load(); rollover(); loadRules() }
            throw failure
        }
    }

    private fun save() {
        val c = JSONArray().also { a -> cats.forEach { a.put(JSONObject().put("n", it.name).put("k", it.keywords).put("b", it.budget).put("p", it.period).put("d", it.startDay).put("s", it.periodStart)) } }
        val t = JSONArray().also { a -> txns.forEach { a.put(JSONObject().put("i", it.id).put("a", it.amount).put("m", it.merchant).put("c", it.category).put("t", it.time).put("n", it.income).put("k", it.counted).put("l", it.later).put("pl", it.planId).put("sp", it.split).put("bp", it.billPay).put("nt", it.note).put("rb", it.reimb)) } }
        val h = JSONArray().also { a -> snaps.forEach { a.put(JSONObject().put("i", it.id).put("c", it.category).put("s", it.start).put("e", it.end).put("b", it.budget).put("a", it.spent)) } }
        sp().edit().putString("cats", c.toString()).putString("txns", t.toString()).putString("snaps", h.toString()).apply()
        refreshWidget()
    }

    fun startOf(c: Category, now: Long = System.currentTimeMillis()): Long {
        if (c.period == "CYCLE") return cycle.value?.start ?: startOf(c.copy(period = "MONTHLY"), now)
        val cal = Calendar.getInstance().apply {
            timeInMillis = now; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        when (c.period) {
            "DAILY" -> {}
            "WEEKLY" -> cal.add(Calendar.DAY_OF_MONTH, -((cal.get(Calendar.DAY_OF_WEEK) + 5) % 7))
            "YEARLY" -> cal.set(Calendar.DAY_OF_YEAR, 1)
            else -> { cal.set(Calendar.DAY_OF_MONTH, c.startDay.coerceIn(1, 28)); if (cal.timeInMillis > now) cal.add(Calendar.MONTH, -1) }
        }
        return cal.timeInMillis
    }

    fun nextOf(c: Category, start: Long): Long {
        val cal = Calendar.getInstance().apply { timeInMillis = start }
        when (c.period) {
            "DAILY" -> cal.add(Calendar.DAY_OF_MONTH, 1)
            "WEEKLY" -> cal.add(Calendar.DAY_OF_MONTH, 7)
            "YEARLY" -> cal.add(Calendar.YEAR, 1)
            else -> cal.add(Calendar.MONTH, 1)
        }
        return cal.timeInMillis
    }

    @Synchronized fun rollover() {
        if (!ready) return
        val now = System.currentTimeMillis()
        var changed = false
        for (i in cats.indices) {
            val c = cats[i]
            if (c.period == "CYCLE") { if (c.periodStart == 0L) { cats[i] = c.copy(periodStart = startOf(c, now)); changed = true }; continue }
            val cur = startOf(c, now)
            if (c.periodStart == 0L) { cats[i] = c.copy(periodStart = cur); changed = true; continue }
            if (c.periodStart < cur) {
                var s = c.periodStart
                var n = 0
                while (s < cur && n < 36) {
                    val e = nextOf(c, s)
                    val sp = txns.filter { !it.income && it.time >= s && it.time < e }.sumOf { catAmt(it, c.name) }
                    if (c.budget > 0 || sp > 0) snaps.add(0, Snap("${c.name}:$s", c.name, s, e, c.budget, sp))
                    s = e; n++
                }
                cats[i] = c.copy(periodStart = cur); changed = true
            }
        }
        if (changed) save()
    }

    private fun loadRules() {
        rules.clear(); ignored.clear(); seen.clear()
        val s = sp()
        if (!s.contains("rules")) {
            rules.addAll(listOf(Rule("r1", "", "invoice", "IGNORE"), Rule("r2", "com.google.android.gm", "maybank", "ONLY"), Rule("r3", "com.google.android.gm", "mae", "ONLY")))
            saveRules()
        } else JSONArray(s.getString("rules", "[]")).let { a ->
            for (i in 0 until a.length()) a.getJSONObject(i).let { rules.add(Rule(it.getString("i"), it.getString("p"), it.getString("k"), it.getString("m"))) }
        }
        JSONArray(s.getString("ign", "[]")).let { a -> for (i in 0 until a.length()) a.getJSONObject(i).let { ignored.add(Ign(it.getLong("t"), it.getString("p"), it.getString("x"))) } }
        JSONArray(s.getString("seen", "[]")).let { a -> for (i in 0 until a.length()) seen.add(a.getString(i)) }
        if (!s.getBoolean("ign_purged", false)) { ignored.clear(); s.edit().putBoolean("ign_purged", true).apply(); saveRules() }
    }
    private fun saveRules() {
        val r = JSONArray().also { a -> rules.forEach { a.put(JSONObject().put("i", it.id).put("p", it.pkg).put("k", it.keyword).put("m", it.mode)) } }
        val g = JSONArray().also { a -> ignored.forEach { a.put(JSONObject().put("t", it.time).put("p", it.pkg).put("x", it.text)) } }
        val n = JSONArray().also { a -> seen.forEach { a.put(it) } }
        sp().edit().putString("rules", r.toString()).putString("ign", g.toString()).putString("seen", n.toString()).apply()
    }
    fun addRule(r: Rule) { rules.add(r); saveRules() }
    fun delRule(r: Rule) { rules.remove(r); saveRules() }
    fun noteSeen(pkg: String) { if (pkg in seen) return; seen.add(0, pkg); while (seen.size > 40) seen.removeAt(seen.lastIndex); saveRules() }
    fun logIgnored(pkg: String, text: String) { ignored.add(0, Ign(System.currentTimeMillis(), pkg, text)); while (ignored.size > 20) ignored.removeAt(ignored.lastIndex); saveRules() }
    private fun matches(kw: String, text: String) = kw.isNotBlank() && Regex("\\b" + Regex.escape(kw.trim()), RegexOption.IGNORE_CASE).containsMatchIn(text)
    fun filterReason(pkg: String, text: String): String? {
        rules.firstOrNull { it.mode == "IGNORE" && (it.pkg.isBlank() || it.pkg == pkg) && matches(it.keyword, text) }?.let { return "Ignore: " + it.keyword }
        val only = rules.filter { it.mode == "ONLY" && it.pkg == pkg }
        if (only.isNotEmpty() && only.none { matches(it.keyword, text) }) return "Only record if: " + only.joinToString("/") { it.keyword }
        return null
    }
    fun allowed(pkg: String, text: String): Boolean {
        if (rules.any { it.mode == "IGNORE" && (it.pkg.isBlank() || it.pkg == pkg) && matches(it.keyword, text) }) return false
        val only = rules.filter { it.mode == "ONLY" && it.pkg == pkg }
        return only.isEmpty() || only.any { matches(it.keyword, text) }
    }
    fun appLabel(pkg: String): String = try { val pm = ctx.packageManager; pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() } catch (e: Exception) { pkg }
    private fun loadUi() {
        val s = sp()
        val ord = (s.getString("bord", "") ?: "").split(",").filter { it in allMods }
        bOrder.clear(); bOrder.addAll(ord + allMods.filter { it !in ord })
        bHidden.clear(); bHidden.addAll((s.getString("bhid", "") ?: "").split(",").filter { it in allMods })
        cmpPeriod.value = s.getString("cmpP", "M") ?: "M"
        cmpCats.clear(); cmpCats.addAll((s.getString("cmpC", "") ?: "").split("|").filter { it.isNotBlank() })
        if (cmpCats.isEmpty()) cmpCats.add("Total")
    }
    private fun saveUi() {
        sp().edit().putString("bord", bOrder.joinToString(",")).putString("bhid", bHidden.joinToString(",")).putString("cmpP", cmpPeriod.value).putString("cmpC", cmpCats.joinToString("|")).apply()
    }
    fun moveModule(id: String, dir: Int) {
        val i = bOrder.indexOf(id); val j = i + dir
        if (i < 0 || j < 0 || j >= bOrder.size) return
        bOrder.removeAt(i); bOrder.add(j, id); saveUi()
    }
    fun setModuleVisible(id: String, v: Boolean) { if (v) bHidden.remove(id) else if (id !in bHidden) bHidden.add(id); saveUi() }
    fun resetModules() { bOrder.clear(); bOrder.addAll(allMods); bHidden.clear(); saveUi() }
    fun setCmpPeriod(p: String) { cmpPeriod.value = p; saveUi() }
    fun toggleCmp(name: String) {
        if (name in cmpCats) { if (cmpCats.size > 1) cmpCats.remove(name) } else { if (cmpCats.size >= 3) cmpCats.removeAt(0); cmpCats.add(name) }
        saveUi()
    }
    private fun refreshWidget() { try { BalanceWidget.refresh(ctx) } catch (_: Exception) { } }
    fun exportCsv(): String {
        // Quote CSV fields and neutralize spreadsheet formulas in imported/user text.
        // The apostrophe is added only when the first non-whitespace character is
        // a formula trigger; ordinary values are exported unchanged.
        fun q(x: String): String {
            val formulaStart = x.trimStart().firstOrNull()?.let { it == '=' || it == '+' || it == '-' || it == '@' } == true
            val safe = if (formulaStart) "'$x" else x
            return "\"" + safe.replace("\"", "\"\"") + "\""
        }
        val f = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
        val sb = StringBuilder("Date,Merchant,Amount,Type,Category,Notes,Note\n")
        txns.sortedBy { it.time }.forEach { t ->
            val notes = listOfNotNull(if (t.later) "SPayLater" else null, if (t.billPay) "SPayLater bill payment" else null,
                if (t.split.isNotBlank()) "Split: " + parts(t).joinToString("; ") { String.format(java.util.Locale.US, "%s %.2f", it.first, it.second) } else null).joinToString(" | ")
            sb.append(f.format(java.util.Date(t.time))).append(',').append(q(t.merchant)).append(',').append(String.format(java.util.Locale.US, "%.2f", t.amount)).append(',')
                .append(if (t.income) "Income" else "Expense").append(',').append(q(t.category)).append(',').append(q(notes)).append(',').append(q(t.note)).append('\n')
        }
        return sb.toString()
    }
    fun payoff(d: Debt): Pair<Int, Long>? {
        if (d.monthly <= 0 || d.balance <= 0.005) return null
        val n = Math.ceil(d.balance / d.monthly - 0.0001).toInt().coerceAtLeast(1)
        val c = Calendar.getInstance()
        if (d.months > 0) { val nd = nextDue(d); if (nd > 0) c.timeInMillis = nd }
        else if (d.due > 0) { c.set(Calendar.DAY_OF_MONTH, minOf(d.due, 28)); if (c.timeInMillis < System.currentTimeMillis()) c.add(Calendar.MONTH, 1) }
        else c.add(Calendar.MONTH, 1)
        c.add(Calendar.MONTH, n - 1)
        return n to c.timeInMillis
    }
    private fun saveC() {
        val t = JSONArray().also { a -> tpls.forEach { a.put(JSONObject().put("i", it.id).put("n", it.name).put("a", it.amount).put("d", it.due).put("g", it.catName).put("b", it.debtId).put("rb", it.reimb).put("wh", it.who)) } }
        val m = JSONArray().also { a -> items.forEach { a.put(JSONObject().put("i", it.id).put("n", it.name).put("a", it.amount).put("d", it.due).put("p", it.paid).put("t", it.txnId).put("g", it.catName).put("b", it.debtId).put("pp", it.paidPart).put("rb", it.reimb).put("wh", it.who).put("rc", it.recv)) } }
        val h = JSONArray().also { a -> csnaps.forEach { a.put(JSONObject().put("i", it.id).put("s", it.start).put("e", it.end).put("y", it.salary).put("c", it.committed).put("x", it.spent).put("n", it.income).put("ci", it.carryIn).put("co", it.carryOut)) } }
        val c = cycle.value?.let { JSONObject().put("s", it.start).put("y", it.salary).put("x", it.next).put("c", it.carry).toString() } ?: ""
        val rj = JSONArray().also { a -> rcvs.forEach { a.put(JSONObject().put("i", it.itemId).put("t", it.txnId).put("a", it.amount)) } }
        val lj2 = JSONArray().also { a -> links.forEach { a.put(JSONObject().put("t", it.txnId).put("i", it.itemId).put("a", it.amount)) } }
        val dj = JSONArray().also { a -> debts.forEach { a.put(JSONObject().put("i", it.id).put("n", it.name).put("t", it.total).put("b", it.balance).put("m", it.monthly).put("d", it.due).put("f", it.firstDue).put("k", it.months).put("g", it.group)) } }
        val lj = JSONArray().also { a -> dlogs.forEach { a.put(JSONObject().put("d", it.debtId).put("i", it.itemId).put("t", it.time).put("a", it.amount)) } }
        sp().edit().putString("rcvs", rj.toString()).putString("links", lj2.toString()).putString("debts", dj.toString()).putString("dlogs", lj.toString()).putString("tpl", t.toString()).putString("items", m.toString()).putString("csnaps", h.toString()).putString("cyc", c).apply()
        refreshWidget()
    }
    fun cycleSpent(): Double { val c = cycle.value ?: return 0.0; return txns.filter { !it.income && !it.later && it.time >= c.start }.sumOf { it.amount } }
    fun cycleBought(): Double { val c = cycle.value ?: return 0.0; return txns.filter { !it.income && !it.billPay && !it.reimb && it.time >= c.start }.sumOf { it.amount } }
    fun unpaid(): Double = items.filter { !it.paid && !it.reimb }.sumOf { it.amount - it.paidPart } + billReserve()
    fun cycleIncome(): Double { val c = cycle.value ?: return 0.0; return txns.filter { it.income && it.counted && it.time >= c.start }.sumOf { it.amount } }
    fun paidManual(): Double = items.filter { it.paid && it.txnId.isEmpty() }.sumOf { it.amount - it.paidPart }
    fun spentAll(): Double = cycleSpent() + paidManual() + billCash()
    fun cashLeft(): Double = (cycle.value?.salary ?: 0.0) + (cycle.value?.carry ?: 0.0) + cycleIncome() - spentAll()
    fun paidTotal(i: Item): Double = if (i.paid) i.amount else i.paidPart
    fun outstanding(i: Item): Double = if (i.reimb) (paidTotal(i) - i.recv).coerceAtLeast(0.0) else 0.0
    fun toReceive(): Double = items.sumOf { outstanding(it) }
    fun cycleLeft(): Double = cashLeft() - unpaid() + toReceive()
    fun suggestions(): List<Pair<Item, Txn>> {
        val cut = System.currentTimeMillis() - 45L * 86400000L
        val used = rcvs.map { it.txnId }.toSet()
        val out = ArrayList<Pair<Item, Txn>>()
        for (t in txns) if (t.income && t.time > cut && t.id !in used) {
            val i = items.firstOrNull { x -> outstanding(x) > 0.005 && Math.abs(outstanding(x) - t.amount) < 0.005 && out.none { it.first.id == x.id } }
            if (i != null) out.add(i to t)
        }
        return out
    }
    fun receive(i: Item, amount: Double, incomeTxnId: String?) {
        val k = items.indexOfFirst { it.id == i.id }; if (k < 0) return
        val amt = minOf(amount, outstanding(items[k])); if (amt <= 0.005) return
        var tid = incomeTxnId
        if (tid == null) {
            tid = "rcv:" + System.nanoTime()
            val l = (txns + Txn(tid, amt, items[k].who.ifBlank { items[k].name }, "Income", System.currentTimeMillis(), true, true)).sortedByDescending { it.time }
            txns.clear(); txns.addAll(l)
        } else { val ti = txns.indexOfFirst { it.id == tid }; if (ti >= 0) txns[ti] = txns[ti].copy(counted = true) }
        items[k] = items[k].copy(recv = items[k].recv + amt)
        rcvs.add(Rcv(i.id, tid, amt))
        save(); saveC()
    }
    fun undoReceive(r: Rcv) {
        rcvs.remove(r)
        val k = items.indexOfFirst { it.id == r.itemId }
        if (k >= 0) items[k] = items[k].copy(recv = (items[k].recv - r.amount).coerceAtLeast(0.0))
        if (r.txnId.startsWith("rcv:")) txns.removeAll { it.id == r.txnId }
        save(); saveC()
    }
    private fun refreshReimb(txnId: String) {
        val ti = txns.indexOfFirst { it.id == txnId }; if (ti < 0) return
        val ls = linksOf(txnId)
        val all = ls.isNotEmpty() && ls.all { l -> items.firstOrNull { it.id == l.itemId }?.reimb == true }
        if (txns[ti].reimb != all) { txns[ti] = txns[ti].copy(reimb = all); save() }
    }
    fun startCycle(salary: Double, start: Long, next: Long, chosen: List<Tpl>, carry: Double = 0.0) {
        val old = cycle.value
        if (old != null) csnaps.add(0, CSnap("c:${old.start}", old.start, start, old.salary, unpaid(),
            txns.filter { !it.income && !it.later && it.time >= old.start && it.time < start }.sumOf { it.amount } + paidManual() +
                dlogs.filter { it.itemId == "bill" && it.time >= old.start && it.time < start }.sumOf { it.amount },
            txns.filter { it.income && it.counted && it.time >= old.start && it.time < start }.sumOf { it.amount }, old.carry, carry))
        for (i in cats.indices) {
            val c = cats[i]
            if (c.period != "CYCLE") continue
            if (c.periodStart in 1 until start) {
                val sp = txns.filter { !it.income && it.time >= c.periodStart && it.time < start }.sumOf { catAmt(it, c.name) }
                if (c.budget > 0 || sp > 0) snaps.add(0, Snap("${c.name}:${c.periodStart}", c.name, c.periodStart, start, c.budget, sp))
            }
            cats[i] = c.copy(periodStart = start)
        }
        val keep = items.filter { i -> !i.paid && tpls.none { it.id == i.id } && chosen.none { it.id == i.id } }.map { it.copy(amount = (it.amount - it.paidPart).coerceAtLeast(0.0), paidPart = 0.0) }
        cycle.value = Cycle(start, salary, next, carry)
        val keepR = items.filter { outstanding(it) > 0.005 }.map { it.copy(id = it.id + "-c", amount = paidTotal(it), paid = true, paidPart = paidTotal(it), txnId = "carried") }
        items.clear(); items.addAll(chosen.map { Item(it.id, it.name, it.amount, it.due, false, "", it.catName, it.debtId, 0.0, it.reimb, it.who) }); items.addAll(keep.filter { !it.reimb || !it.paid }); items.addAll(keepR)
        save(); saveC()
    }
    fun editCycle(salary: Double, next: Long, carry: Double = 0.0) { cycle.value = cycle.value?.copy(salary = salary, next = next, carry = carry); saveC() }
    fun togglePaid(i: Item) { val k = items.indexOf(i); if (k >= 0) { items[k] = i.copy(paid = !i.paid, txnId = ""); payDebt(i, !i.paid); saveC() } }
    fun saveDebt(old: Debt?, n: Debt) {
        if (old == null) debts.add(n) else { val k = debts.indexOf(old); if (k >= 0) debts[k] = n }
        if (n.balance <= 0.005) tpls.removeAll { it.debtId == n.id }
        else if (n.months > 0) {
            for (k in tpls.indices) if (tpls[k].id == n.id) tpls[k] = tpls[k].copy(amount = n.monthly)
            for (k in items.indices) if (items[k].id == n.id && !items[k].paid) items[k] = items[k].copy(amount = n.monthly)
        }
        saveC()
    }
    fun delDebt(d: Debt) {
        debts.remove(d); dlogs.removeAll { it.debtId == d.id && !it.itemId.startsWith("bill") }
        if (txns.removeAll { it.planId == d.id }) save()
        for (k in items.indices) if (items[k].debtId == d.id) items[k] = items[k].copy(debtId = "")
        for (k in tpls.indices) if (tpls[k].debtId == d.id) tpls[k] = tpls[k].copy(debtId = "")
        saveC()
    }
    fun dueEnd(t: Long): Long {
        val c = Calendar.getInstance().apply { timeInMillis = t; if (get(Calendar.DAY_OF_MONTH) > 20) add(Calendar.MONTH, 1) }
        c.set(Calendar.DAY_OF_MONTH, 1); c.add(Calendar.MONTH, 1)
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }
    fun nextDue(d: Debt): Long {
        if (d.firstDue <= 0 || d.monthly <= 0) return 0L
        val paid = ((d.total - d.balance) / d.monthly + 0.0001).toInt().coerceIn(0, maxOf(d.months - 1, 0))
        val c = Calendar.getInstance().apply { timeInMillis = d.firstDue }
        if (c.get(Calendar.DAY_OF_MONTH) != 1) { c.set(Calendar.DAY_OF_MONTH, 1); c.add(Calendar.MONTH, 1) }
        c.add(Calendar.MONTH, paid)
        return c.timeInMillis
    }
    private fun clearPlan(id: String) {
        debts.removeAll { it.id == id }; dlogs.removeAll { it.debtId == id && !it.itemId.startsWith("bill") }; tpls.removeAll { it.id == id }; items.removeAll { it.id == id && !it.paid }
        saveC()
    }
    fun setLater(t: Txn, on: Boolean, months: Int, fee: Double, paid: Int = 0) {
        val i = txns.indexOfFirst { it.id == t.id }; if (i < 0) return
        val cur = txns[i]
        if (cur.planId.isNotBlank()) clearPlan(cur.planId)
        if (!on) { txns[i] = cur.copy(later = false, planId = ""); save(); return }
        val total = cur.amount * (1 + fee / 100.0 * months)
        val monthly = total / months
        val bal = (total - paid.coerceIn(0, months) * monthly).coerceAtLeast(0.0)
        val d = Debt(("pl" + cur.id.hashCode()), "SPayLater · ${cur.merchant}".take(40), total, bal, monthly, 31, dueEnd(cur.time), months)
        debts.add(d)
        if (bal > 0.005) {
            tpls.add(Tpl(d.id, d.name, monthly, 31, cur.category, d.id))
            if (cycle.value != null) items.add(Item(d.id, d.name, monthly, 31, false, "", cur.category, d.id))
        }
        txns[i] = cur.copy(later = true, planId = d.id)
        save(); saveC()
    }
    data class Bill(val month: Long, val total: Double, val parts: List<Pair<Debt, Double>>)
    fun amountDue(d: Debt): Double {
        val paid = d.total - d.balance
        val k = minOf(maxOf(d.months - 1, 0), Math.floor(paid / d.monthly + 0.0001).toInt())
        val instal = if (k == d.months - 1) d.total - d.monthly * k else d.monthly
        return minOf(d.balance, instal - (paid - d.monthly * k)).coerceAtLeast(0.0)
    }
    fun bill(): Bill? {
        val ps = debts.filter { it.months > 0 && it.monthly > 0 && it.balance > 0.005 }
        if (ps.isEmpty()) return null
        val due = ps.minOf { nextDue(it) }
        val parts = ps.filter { nextDue(it) == due }.map { it to amountDue(it) }
        return Bill(due, parts.sumOf { it.second }, parts)
    }
    private fun reserveLimit(): Long {
        val c = Calendar.getInstance()
        c.set(Calendar.DAY_OF_MONTH, 1); c.add(Calendar.MONTH, 1)
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }
    fun billReserved(b: Bill): Boolean = b.month <= reserveLimit()
    private fun billReserve(): Double { val b = bill() ?: return 0.0; return if (billReserved(b)) b.total else 0.0 }
    private fun billCash(): Double { val c = cycle.value ?: return 0.0; return dlogs.filter { it.itemId == "bill" && it.time >= c.start }.sumOf { it.amount } }
    fun undoPayment(l: DebtLog) {
        val i = dlogs.indexOf(l); if (i < 0) return
        dlogs.removeAt(i)
        if (l.itemId.startsWith("billtx:")) { val ti = txns.indexOfFirst { it.id == l.itemId.removePrefix("billtx:") }; if (ti >= 0) { txns[ti] = txns[ti].copy(billPay = false); save() } }
        val k = debts.indexOfFirst { it.id == l.debtId }
        if (k >= 0) debts[k] = debts[k].copy(balance = debts[k].balance + l.amount)
        saveC()
    }
    fun payBill(amount: Double, txnId: String? = null) {
        val b = bill() ?: return
        var left = amount
        for ((d, due) in b.parts) {
            if (left <= 0.005) break
            val pay = minOf(left, due)
            val k = debts.indexOfFirst { it.id == d.id }; if (k < 0) continue
            debts[k] = debts[k].copy(balance = (debts[k].balance - pay).coerceAtLeast(0.0))
            dlogs.add(0, DebtLog(d.id, if (txnId != null) "billtx:$txnId" else "bill", System.currentTimeMillis(), pay))
            left -= pay
        }
        if (txnId != null) { val ti = txns.indexOfFirst { it.id == txnId }; if (ti >= 0) { txns[ti] = txns[ti].copy(billPay = true); save() } }
        saveC()
    }
    private fun autoBill(t: Txn): Boolean {
        val b = bill() ?: return false
        val m = t.merchant.lowercase()
        if (Math.abs(t.amount - b.total) > 0.005 || !(m.contains("shopee") || m.contains("spay"))) return false
        payBill(b.total, t.id); return true
    }
    fun addPlan(name: String, price: Double, months: Int, fee: Double, time: Long, paid: Int, cat: String, count: Boolean) {
        val total = Math.round(price * (1 + fee / 100.0 * months) * 100) / 100.0
        val monthly = Math.floor(total / months * 100) / 100.0
        val bal = if (paid >= months) 0.0 else (total - paid * monthly).coerceAtLeast(0.0)
        val id = "pl" + System.nanoTime()
        debts.add(Debt(id, "SPayLater · $name".take(40), total, bal, monthly, 31, dueEnd(time), months, "SPayLater"))
        if (count) {
            val l = (txns + Txn("pl:$id", price, name, cat, time, false, true, true, id)).sortedByDescending { it.time }
            txns.clear(); txns.addAll(l); save()
            if (cat != "Uncategorized") alert(cat)
        }
        saveC()
    }
    fun debtLabel(id: String): String? = if (id.startsWith("g:")) id.removePrefix("g:") else debts.firstOrNull { it.id == id }?.name
    private fun payDebt(i: Item, paid: Boolean) {
        if (i.debtId.isBlank()) return
        if (paid) payDebtAmt(i.debtId, (i.amount - i.paidPart).coerceAtLeast(0.0), i.id) else reverseCluster(i.id)
    }
    private fun payDebtAmt(debtId: String, amount: Double, tag: String) {
        if (debtId.isBlank() || amount <= 0.005) return
        val isGroup = debtId.startsWith("g:")
        val targets = if (isGroup) debts.filter { it.group == debtId.removePrefix("g:") && it.balance > 0.005 }.sortedBy { val n = nextDue(it); if (n > 0) n else Long.MAX_VALUE }
            else debts.filter { it.id == debtId }
        var left = amount
        for (t in targets) {
            if (left <= 0.005) break
            val x = debts.indexOfFirst { it.id == t.id }; if (x < 0) continue
            val pay = minOf(left, debts[x].balance)
            if (pay <= 0.005) continue
            val nb = (debts[x].balance - pay).coerceAtLeast(0.0)
            if (!isGroup && nb <= 0.005) tpls.removeAll { it.debtId == t.id }
            debts[x] = debts[x].copy(balance = nb)
            dlogs.add(0, DebtLog(t.id, tag, System.currentTimeMillis(), pay))
            left -= pay
        }
        if (isGroup && debts.none { it.group == debtId.removePrefix("g:") && it.balance > 0.005 }) tpls.removeAll { it.debtId == debtId }
    }
    private fun reverseCluster(tag: String) {
        val ls = dlogs.filter { it.itemId == tag }
        val latest = ls.maxOfOrNull { it.time } ?: return
        ls.filter { latest - it.time < 5000 }.forEach { l ->
            val x = debts.indexOfFirst { it.id == l.debtId }
            if (x >= 0) debts[x] = debts[x].copy(balance = debts[x].balance + l.amount)
            dlogs.remove(l)
        }
    }
    private fun reverseAmount(tag: String, amount: Double) {
        var left = amount
        for (l in dlogs.filter { it.itemId == tag }) {
            if (left <= 0.005) break
            val x = debts.indexOfFirst { it.id == l.debtId }
            if (x >= 0) debts[x] = debts[x].copy(balance = debts[x].balance + l.amount)
            left -= l.amount; dlogs.remove(l)
        }
    }
    fun linksOf(txnId: String): List<Link> = links.filter { it.txnId == txnId && items.any { i -> i.id == it.itemId } }
    fun linkPay(txnId: String, item: Item, amt: Double) {
        val k = items.indexOfFirst { it.id == item.id }; if (k < 0) return
        val cur = items[k]
        val a = minOf(amt, cur.amount - cur.paidPart).coerceAtLeast(0.0)
        if (a <= 0.005) return
        val np = cur.paidPart + a
        val done = np >= cur.amount - 0.005
        items[k] = cur.copy(paidPart = np, paid = done, txnId = if (done) txnId else cur.txnId)
        links.add(Link(txnId, cur.id, a))
        payDebtAmt(cur.debtId, a, "lk:$txnId:${cur.id}")
        refreshReimb(txnId)
        saveC()
    }
    fun unlink(l: Link) {
        links.remove(l)
        reverseAmount("lk:${l.txnId}:${l.itemId}", l.amount)
        val k = items.indexOfFirst { it.id == l.itemId }
        if (k >= 0) {
            val cur = items[k]
            val np = (cur.paidPart - l.amount).coerceAtLeast(0.0)
            val done = np >= cur.amount - 0.005
            items[k] = cur.copy(paidPart = np, paid = done, txnId = if (done) (links.lastOrNull { it.itemId == cur.id }?.txnId ?: "") else "")
        }
        saveC()
        refreshReimb(l.txnId)
        applyLinkSplit(l.txnId)
    }
    private fun ensureCat(name: String) {
        if (name == "Uncategorized" || cats.any { it.name.equals(name, true) }) return
        val c = Category(name, "")
        cats.add(c.copy(periodStart = startOf(c))); save()
    }
    private fun applyLinkSplit(txnId: String) {
        val ti = txns.indexOfFirst { it.id == txnId }; if (ti < 0) return
        val t = txns[ti]
        if (t.reimb) return
        val cats = linksOf(txnId).mapNotNull { l -> items.firstOrNull { it.id == l.itemId }?.let { it.catName.ifBlank { "Commitment" } to l.amount } }
        if (cats.isEmpty()) {
            if (t.category == "Commitment" && t.split.isBlank()) { txns[ti] = t.copy(category = "Uncategorized"); save() }
            return
        }
        cats.map { it.first }.distinct().forEach { ensureCat(it) }
        val by = cats.groupBy({ it.first }, { it.second }).mapValues { it.value.sum() }.toMutableMap()
        val rest = t.amount - by.values.sum()
        if (rest > 0.005) by["Uncategorized"] = (by["Uncategorized"] ?: 0.0) + rest
        if (by.size == 1) { txns[ti] = t.copy(category = by.keys.first(), split = ""); save() } else setSplit(t, by.toList())
    }
    fun linkAll(txnId: String, a: List<Pair<String, Double>>) {
        for ((id, amt) in a) { val i = items.firstOrNull { it.id == id } ?: continue; linkPay(txnId, i, amt) }
        if (a.isNotEmpty() || linksOf(txnId).isNotEmpty()) applyLinkSplit(txnId)
    }
    fun saveItem(old: Item?, n: Item, toList: Boolean) {
        if (old == null) items.add(n) else { val k = items.indexOf(old); if (k >= 0) items[k] = n }
        val t = Tpl(n.id, n.name, n.amount, n.due, n.catName, n.debtId, n.reimb, n.who)
        val ti = tpls.indexOfFirst { it.id == n.id }
        if (ti >= 0) tpls[ti] = t else if (toList) tpls.add(t)
        saveC()
    }
    fun delItem(i: Item, fromList: Boolean) { items.remove(i); if (fromList) tpls.removeAll { it.id == i.id }; saveC() }

    private val partsCache = HashMap<String, List<Pair<String, Double>>>()
    fun parts(t: Txn): List<Pair<String, Double>> {
        if (t.split.isBlank()) return listOf(t.category to t.amount)
        return partsCache.getOrPut(t.split) { val a = JSONArray(t.split); (0 until a.length()).map { a.getJSONArray(it).let { p -> p.getString(0) to p.getDouble(1) } } }
    }
    fun catAmt(t: Txn, cat: String): Double = if (t.billPay || t.reimb) 0.0 else parts(t).filter { it.first == cat }.sumOf { it.second }
    fun setSplit(t: Txn, p: List<Pair<String, Double>>) {
        val i = txns.indexOfFirst { it.id == t.id }; if (i < 0) return
        if (p.isEmpty()) { txns[i] = txns[i].copy(split = ""); save(); return }
        val j = JSONArray().also { a -> p.forEach { a.put(JSONArray().put(it.first).put(it.second)) } }
        txns[i] = txns[i].copy(split = j.toString(), category = p.maxByOrNull { it.second }!!.first)
        save()
        p.map { it.first }.distinct().forEach { alert(it) }
    }
    private fun key(m: String) = m.trim().lowercase()
    private fun saveMem() {
        val o = JSONObject(); mem.forEach { (k, v) -> o.put(k, JSONObject(v as Map<*, *>)) }
        sp().edit().putString("mem", o.toString()).apply()
    }
    fun learnMerchant(m: String, c: String, w: Int, persist: Boolean = true) {
        if (m.isBlank() || c == "Uncategorized" || c == "Income") return
        val mm = mem.getOrPut(key(m)) { HashMap() }
        mm[c] = ((mm[c] ?: 0) + w).coerceAtLeast(0)
        if (mm[c] == 0) mm.remove(c)
        if (persist) saveMem()
    }
    private fun recordCategoryCorrection(
        oldMerchant: String,
        newMerchant: String,
        oldCategory: String,
        newCategory: String
    ) {
        if (newCategory == "Uncategorized" || newCategory == "Income" ||
            cats.none { it.name == newCategory }) return

        learnMerchant(newMerchant, newCategory, 2)
        if (oldCategory != "Uncategorized" && oldCategory != "Income") {
            learnMerchant(oldMerchant, oldCategory, -1)
        }
    }
    fun history(m: String): List<Pair<String, Int>> = (mem[key(m)] ?: emptyMap<String, Int>()).toList().sortedByDescending { it.second }
    fun alts(m: String): List<String> = history(m).filter { h -> cats.any { it.name == h.first } }.drop(1).map { it.first }.take(2)
    fun uncertain(m: String): Boolean { val h = history(m); if (h.size < 2) return false; val tot = h.sumOf { it.second }; return tot > 0 && h[1].second.toDouble() / tot >= 0.3 }
    fun classifyFor(m: String, text: String): String = history(m).firstOrNull { h -> cats.any { it.name == h.first } }?.first ?: classify(text)
    fun topCats(n: Int): List<String> = cats.map { it.name }.sortedByDescending { c -> txns.count { it.category == c } }.take(n)
    fun spent(c: Category): Double = txns.filter { !it.income && it.time >= c.periodStart }.sumOf { catAmt(it, c.name) }

    fun addCat(c: Category) { cats.add(c.copy(periodStart = startOf(c))); reclassify(); save() }
    fun editCat(old: Category, n: Category) {
        val i = cats.indexOf(old); if (i < 0) return
        val ps = if (old.period != n.period || old.startDay != n.startDay) startOf(n) else old.periodStart
        cats[i] = n.copy(periodStart = ps)
        if (old.name != n.name) for (j in txns.indices) if (txns[j].category == old.name) txns[j] = txns[j].copy(category = n.name)
        reclassify()
        save()
    }
    fun delCat(c: Category) { cats.remove(c); save() }
    fun delTxn(t: Txn) {
        // Reverse bill-payment debt logs before removing the transaction.
        dlogs.filter { it.itemId == "billtx:${t.id}" }.toList().forEach { undoPayment(it) }
        txns.removeAll { it.id == t.id }
        linksOf(t.id).forEach { unlink(it) }
        val k = items.indexOfFirst { it.txnId == t.id && links.none { l -> l.itemId == it.id } }
        if (k >= 0) { payDebt(items[k], false); items[k] = items[k].copy(paid = false, txnId = ""); saveC() }
        if (t.id == lastPing) cancelPing()
        if (t.planId.isNotBlank()) clearPlan(t.planId)
        save()
    }
    fun setCat(t: Txn, cat: String) {
        val i = txns.indexOfFirst { it.id == t.id }
        if (i < 0) return
        val old = txns[i]
        if (old.category == cat) return

        txns[i] = old.copy(category = cat)
        if (!old.income) {
            recordCategoryCorrection(old.merchant, old.merchant, old.category, cat)
        }
        save()
        alert(cat)
    }
    private const val WALLET = "com.google.android.apps.walletnfcrel"

    // Keep invalid or unidentified transactions out of persistent storage.
    private fun isValidTxn(t: Txn): Boolean = TransactionRules.isValid(t)

    fun addTxn(t: Txn): Txn? {
        if (!isValidTxn(t)) return null
        rollover()
        if (TransactionRules.hasDuplicateId(txns, t.id)) return null
        val pk = t.id.substringBefore(':')
        // Compare normalized merchant names as well as amount and time. This avoids
        // dropping two unrelated purchases from different apps just because their
        // amounts happen to match.
        fun merchantKey(value: String): String =
            value.lowercase(java.util.Locale.ROOT).filter { it.isLetterOrDigit() }

        val newMerchantKey = merchantKey(t.merchant)
        val i = txns.indexOfFirst { o ->
            val sameAmount = Math.abs(o.amount - t.amount) < 0.005
            val sameType = o.income == t.income
            val oldMerchantKey = merchantKey(o.merchant)
            val sameMerchant = newMerchantKey.isNotBlank() && oldMerchantKey == newMerchantKey
            val closeInTime = Math.abs(o.time - t.time)

            val sameSourceDuplicate =
                o.id.substringBefore(':') == pk &&
                    sameMerchant &&
                    closeInTime < 2 * 60 * 1000

            // Google Wallet may report the same card payment as the bank app.
            // Only bridge those sources when the merchant also matches.
            val walletDuplicate =
                ((t.id.startsWith(WALLET) && !o.id.startsWith(WALLET)) ||
                        (!t.id.startsWith(WALLET) && o.id.startsWith(WALLET))) &&
                    sameMerchant &&
                    closeInTime < 10 * 60 * 1000

            sameAmount && sameType && (sameSourceDuplicate || walletDuplicate)
        }
        if (i >= 0) {
            val old = txns[i]
            if (t.id.startsWith(WALLET) && !old.id.startsWith(WALLET)) {
                txns[i] = t.copy(id = old.id, category = if (t.category == "Uncategorized") old.category else t.category, note = old.note)
                save(); alert(txns[i].category)
            }
            return null
        }
        txns.add(0, t); save()
        if (!t.income) { learnMerchant(t.merchant, t.category, 1); autoPay(t); if (!autoBill(t)) alert(t.category) }
        return t
    }
    fun updateTxn(old: Txn, n: Txn) {
        val i = txns.indexOfFirst { it.id == old.id }; if (i < 0) return
        val current = txns[i]
        // The ID is the stable key used by bill, debt and reimbursement links.
        // Editing transaction details must never replace that identity.
        val updated = n.copy(id = current.id)
        if (!isValidTxn(updated)) return
        txns[i] = updated
        if (!updated.income && updated.category != current.category) {
            recordCategoryCorrection(current.merchant, updated.merchant, current.category, updated.category)
        }
        save()
        if (current.id == lastPing) cancelPing()
        if (!updated.income) alert(updated.category)
    }
    private fun learn(cat: String, m: String) {
        val k = m.trim().lowercase()
        if (k.isEmpty() || k == "manual") return
        val i = cats.indexOfFirst { it.name == cat }; if (i < 0) return
        val c = cats[i]
        if (c.keywords.split(",").map { it.trim().lowercase() }.contains(k)) return
        cats[i] = c.copy(keywords = if (c.keywords.isBlank()) k else c.keywords.trim().trimEnd(',') + "," + k)
        reclassify()
    }
    fun addManual(t: Txn) {
        if (!isValidTxn(t)) return
        rollover()
        if (TransactionRules.hasDuplicateId(txns, t.id)) return
        val l = (txns + t).sortedByDescending { it.time }
        txns.clear(); txns.addAll(l); save()
        if (!t.income) alert(t.category)
    }
    private fun alert(catName: String) {
        val c = cats.firstOrNull { it.name == catName } ?: return
        if (c.budget <= 0) return
        val sp = spent(c)
        val pct = sp / c.budget
        val lvl = if (pct >= 1.0) 100 else if (pct >= 0.8) 80 else 0
        val key = "al:${c.name}:${c.periodStart}"
        if (lvl <= sp().getInt(key, 0)) return
        sp().edit().putInt(key, lvl).apply()
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("budget", "Budget alerts", NotificationManager.IMPORTANCE_HIGH))
        val pi = PendingIntent.getActivity(ctx, c.name.hashCode(), Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val msg = if (lvl == 100) "%s is over budget: RM %.2f of RM %.2f".format(c.name, sp, c.budget) else "%s has used %d%% of its budget".format(c.name, (pct * 100).toInt())
        nm.notify(("b" + c.name).hashCode(), Notification.Builder(ctx, "budget").setSmallIcon(R.drawable.ic_stat_trackit)
            .setContentTitle("Budget alert").setContentText(msg).setContentIntent(pi).setAutoCancel(true).build())
    }
    private fun autoPay(t: Txn) {
        val m = t.merchant.lowercase()
        val k = items.indexOfFirst { !it.paid && Math.abs(it.amount - t.amount) < 0.005 && (m.contains(it.name.lowercase()) || it.name.lowercase().contains(m)) }
        if (k >= 0) { linkPay(t.id, items[k], items[k].amount); if (t.category == "Uncategorized") applyLinkSplit(t.id) }
    }
    private fun reclassify() {
        for (j in txns.indices) if (txns[j].category == "Uncategorized") {
            val c = classifyFor(txns[j].merchant, txns[j].merchant)
            if (c != "Uncategorized") txns[j] = txns[j].copy(category = c)
        }
    }
    fun classify(text: String): String {
        val l = text.lowercase()
        return cats.firstOrNull { c -> c.keywords.split(",").map { it.trim().lowercase() }.filter { it.isNotEmpty() }.any { l.contains(it) } }?.name ?: "Uncategorized"
    }
}
