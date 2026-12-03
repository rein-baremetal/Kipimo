package app.kipimo.core

/**
 * One-page referral note: a short text a person or health worker can share (for example over WhatsApp) with the clinic they are sending someone to.
 * Built from this person's saved screening readings only. Cycle and pregnancy data are never included here.
 * It is a screening summary, not a diagnosis. Nothing is sent by Kipimo: the person shares it themselves.
 */
object Referral {
    class Opts(val reason: String = "", val by: String = "", val days: Int = 14)

    /** t translates a fixed English label into the chosen language (identity for English). */
    fun build(d: AppData, pid: Int, o: Opts = Opts(), t: (String) -> String = { it }, now: Long = System.currentTimeMillis()): List<String> {
        val p = d.person(pid); val f = d.prefs.fac
        val l = ArrayList<String>()
        l.add(t("Kipimo referral note"))
        l.add(t("Date:") + " " + dateShort(now) + " " + timeStr(now))
        l.add(t("Patient:") + " " + p.name + " (" + t(Lists.GP[p.g.coerceIn(0, Lists.GP.size - 1)]) + ")")
        if (o.by.isNotBlank()) l.add(t("Prepared by:") + " " + o.by.trim())
        if (f != null && (f.name.isNotEmpty() || f.phone.isNotEmpty())) l.add(t("Clinic:") + " " + listOf(f.name, f.phone).filter { it.isNotEmpty() }.joinToString(", "))
        if (o.reason.isNotBlank()) l.add(t("Reason for referral:") + " " + o.reason.trim())

        val since = now - o.days.toLong() * DAY_MS
        val rs = d.readings.filter { it.pid == pid && it.ts >= since && it.lvl != "fail" && Integrity.countable(it) }
        val latest = rs.groupBy { it.tool }.map { (_, v) -> v.maxByOrNull { it.ts }!! }
            .sortedWith(compareBy({ -rank(it.lvl) }, { -it.ts }))
        l.add("")
        if (latest.isEmpty()) {
            l.add(t("No screening readings in the last days."))
        } else {
            l.add(t("Screening findings (latest per test):"))
            for (r in latest) {
                val name = t(Tools.get(r.tool)?.name ?: r.tool)
                l.add("- " + name + ": " + r.big + (if (r.unit.isNotEmpty()) " " + r.unit else "") + ", " + t(r.lab) + " (" + dateShort(r.ts) + " " + timeStr(r.ts) + ")")
                if (r.lvl == "warn" || r.lvl == "bad") l.add("  " + t(Tools.adviceOf(r).t ?: ""))
                if (r.note.isNotBlank()) l.add("  " + t("Note:") + " " + r.note.trim())
            }
            val flagged = latest.count { it.lvl == "warn" || it.lvl == "bad" }
            l.add(if (flagged == 0) t("None of the latest readings was flagged.") else t("Flagged readings:") + " " + flagged)
        }

        val sym = rs.filter { daysAgo(it.ts, now) <= 3 }.flatMap { it.sym }.distinct()
        if (sym.isNotEmpty()) l.add(t("Symptoms reported:") + " " + sym.joinToString(", ") { t(it) })

        val meds = d.meds.filter { it.pid == pid && it.day <= it.days }
        if (meds.isNotEmpty()) {
            l.add("")
            l.add(t("Medicines in use (as entered by the person):"))
            for (m in meds.take(8)) l.add("- " + m.name + (if (m.rx.isNotBlank()) " " + m.rx else ""))
        }

        l.add("")
        l.add(t("This is a phone screening summary. It is not a diagnosis or a lab result."))
        if (rs.any { it.tool == "pd" }) l.add(Disc.line("pd", d.prefs.lang))
        l.add(t("Made with Kipimo. Nothing was sent by the app."))
        return l
    }

    fun text(d: AppData, pid: Int, o: Opts = Opts(), t: (String) -> String = { it }, now: Long = System.currentTimeMillis()): String = build(d, pid, o, t, now).joinToString("\n")

    private fun rank(lvl: String) = when (lvl) { "bad" -> 3; "warn" -> 2; "info" -> 1; else -> 0 }
}
