package app.kipimo.core

class Adv(val t: String?, val b: String?)

class Tool(
    val id: String, val n: Int, val name: String, val sub: String, val group: String, val color: Long, val icon: String,
    val sensor: String, val kind: String, val viz: String, val ref: String,
    val steps: List<String>, val fix: String, val lock: Boolean = false, val live: Boolean = true,
    val adv: Map<String, Adv> = emptyMap(), val optLabel: String? = null, val opts: List<Pair<String, Int>> = emptyList(),
)

class Tier(val key: String, val name: String, val ex: String, val hw: String, val ae: Boolean, val awb: Boolean, val fps: Int, val res: String, val acc: Int, val unc: Double)

object Tools {
    val TIERS = listOf(
        Tier("entry", "Entry", "Tecno Spark, Itel A-series class", "LEGACY", false, false, 15, "320×240", 50, 1.6),
        Tier("mid", "Mid-range", "Infinix Hot, Samsung A-series class", "LIMITED", true, true, 30, "320×240", 100, 1.0),
        Tier("high", "Flagship", "Pixel and Galaxy S class", "FULL", true, true, 60, "640×480", 200, 0.7),
    )
    fun tier(k: String): Tier = TIERS.firstOrNull { it.key == k } ?: TIERS[0]
    fun fps(t: Tier, low: Boolean): Int = if (low) 15 else t.fps

    val GROUPS = listOf("cam" to "Camera and flash", "breath" to "Breathing and voice", "move" to "Movement", "cyc" to "Cycle and pregnancy", "mozzie" to "Mosquito protection")

    val ALL: List<Tool> = listOf(
        Tool("crt", 1, "Capillary refill", "Press, release, time the colour return", "cam", 0xFFFF3B30, "drop", "Camera and torch", "cam", "wave",
            "Over 2 s re-test, over 3 s go today",
            listOf("Cover the camera and flash with a fingertip, lightly", "Press firmly until the tip goes pale", "Release. The timer stops when the pulse returns"), "Press lightly and keep still", lock = true,
            adv = mapOf(
                "warn" to Adv(null, "Warm the hand, rest 5 minutes and test again. If it is still slow, visit a health facility within a day or two."),
                "bad" to Adv(null, "A refill time over 3 seconds can go with dehydration or poor circulation. Go to the nearest health facility today, and straight away if the person is weak, very pale or confused."))),
        Tool("rr", 2, "Child breathing rate", "Counts breaths for 60 seconds", "breath", 0xFF32ADE6, "wind", "Chest accelerometer", "imu", "wave",
            "Fast at 50+ (under 1) or 40+ (1–4) a minute",
            listOf("Keep the child calm and quiet", "Rest the phone flat on the chest or upper belly", "Hold still for one minute while it counts"), "Keep the phone still on the chest",
            adv = mapOf(
                "ok" to Adv(null, "Breathing is not fast for this age. If the child still has fever, cough with trouble feeding, or looks unwell, see a health worker."),
                "info" to Adv("Saved for your records", "The cut-offs here are for children under 5. See a health worker if breathing looks hard or fast."),
                "bad" to Adv(null, "Fast breathing in a child under 5 can be a sign of pneumonia. Go to the nearest health facility today. Go straight away if the child cannot drink or feed, vomits everything, has fits, is very sleepy, or the lower chest pulls in when breathing.")),
            optLabel = "Child’s age", opts = listOf("Under 2 months" to 60, "2–11 months" to 50, "12–59 months" to 40)),
        Tool("pupil", 3, "Pupil light reflex", "Flash, then time the squeeze", "cam", 0xFFAF52DE, "eye", "Camera and torch", "cam", "pupil",
            "Over 300 ms counts as slow",
            listOf("Sit in a dim room with a little light on the face", "Cover one eye. Hold the phone 15 cm from the other, torch toward the eye", "Look straight ahead. The flash fires once"), "Hold the phone steadier", lock = true, live = true,
            adv = mapOf(
                "info" to Adv("Saved for your records", "A response was seen. That does not rule out an eye or head injury. After a knock to the head, or if you are worried, visit a health facility."),
                "warn" to Adv(null, "A slow response alone is not a diagnosis. Re-test in a dim room and compare with an earlier reading. After a knock to the head, visit a health facility."))),
        Tool("tremor", 4, "Tremor", "Frequency and size of hand shake", "move", 0xFFFF9500, "wave", "Accelerometer", "imu", "wave",
            "No limit, tracked over time",
            listOf("Sit with your forearm supported", "Rest the phone on the back of your hand", "Hold your hand out and stay relaxed"), "Hold the phone still against your hand",
            adv = mapOf("info" to Adv("Saved for your records", "If the shake is new, getting worse, or gets in the way of daily tasks, mention it at your next health facility visit."))),
        Tool("gait", 5, "Gait and balance", "Sway over 10 seconds, standing", "move", 0xFF34C759, "walk", "Accelerometer", "imu", "dot",
            "45+ some sway, 60+ raised",
            listOf("Put the phone in a belt or waistband pocket", "Stand on a firm floor, feet together", "Stay still with eyes open"), "Stand still and keep the phone snug",
            adv = mapOf(
                "warn" to Adv(null, "More sway than a steady reading. Clear trip hazards and mention it at your next health facility visit. See a health worker sooner if you have had falls or dizziness."),
                "bad" to Adv("Book a health facility visit soon", "Raised sway means a higher risk of falls. Visit a health facility this week, and go today after a fall with pain, a knock to the head, or dizziness."))),
        Tool("cough", 6, "Cough recorder", "Counts and times coughs", "breath", 0xFF5856D6, "mic", "Microphone", "mic", "bars",
            "No limit, kept for a clinician",
            listOf("Hold the phone 30 cm from your mouth", "Cough three times, with a pause between", "Stay quiet otherwise"), "Move to a quieter spot",
            adv = mapOf("info" to Adv("Saved for your records", "Visit a health facility if a cough lasts more than 2 weeks, or comes with blood, fever, night sweats or weight loss."))),
        Tool("spiro", 7, "Blow test", "Compare with your own best", "breath", 0xFF00C7BE, "gauge", "Microphone", "mic", "wave",
            "Under 80% of your best",
            listOf("Hold the phone 5 cm from your lips", "Breathe in fully", "Blow out hard and long, once"), "Move to a quieter spot",
            adv = mapOf("warn" to Adv(null, "Lower than your usual. Rest and test again. If you are wheezy or short of breath, visit a health facility."))),
        Tool("pd", 10, "Pupillary distance", "Card scale, both eyes, distance in mm", "cam", 0xFF0A7AFF, "eye", "Front camera", "cam", "pd",
            "Typical adult far PD about 54 to 74 mm (mean about 60 to 65 mm)",
            listOf("For the best accuracy: face a window or bright lamp, keep the light on your face (not behind you), take off glasses if they glare, and hold still.",
                "Hold a credit or debit card flat against your forehead, long edge horizontal and fully visible. Hold the phone at arm’s length with the selfie camera.",
                "Look at the dot next to the camera. Stay still until both eyes are marked and the card is recognised. You will do this three times."),
            "Hold still, face the light, keep the card flat on your forehead with the full long edge visible, look at the dot", live = true,
            adv = mapOf("info" to Adv("Saved for records", "Useful for glasses, VR or optics fitting. It is not a neurological test. If one pupil looks much larger or reacts differently, that belongs in the pupil light reflex reading, not PD."))),
        Tool("cycle", 11, "Cycle", "Period log and estimates", "cyc", 0xFFE5364B, "drop", "Manual log", "log", "log", "Estimates only", emptyList(), "", live = true),
        Tool("preg", 12, "Pregnancy", "Dates, visits and danger signs", "cyc", 0xFF8E4EC6, "pill", "Manual log", "log", "log", "Estimates only", emptyList(), "", live = true),
        Tool("mozzie", 9, "Mosquito sound", "Listens for wingbeats and tunes a counter tone", "mozzie", 0xFF34C759, "wave", "Microphone and speaker", "mic", "bars", "", emptyList(), ""),
    )
    fun get(id: String): Tool? = ALL.firstOrNull { it.id == id }

    val ADV = mapOf(
        "ok" to Adv("No action needed", "Keep an eye out and re-test if you feel unwell or things change."),
        "info" to Adv("Saved for your records", "Share it with a health worker if you are worried or the trend changes."),
        "warn" to Adv("Consider visiting a health facility", "Rest for 5 minutes and test again. If it stays out of range, visit a health facility within a day or two."),
        "bad" to Adv("Visit the nearest health facility today", "Do not wait for it to pass. Take this summary with you."),
    )
    fun adviceOf(r: Reading): Adv {
        if (r.lvl == "fail") return Adv("No reading", "The signal was too weak, so no number was produced.")
        val base = ADV[r.lvl] ?: ADV["info"]!!
        val o = get(r.tool)?.adv?.get(r.lvl)
        return Adv(o?.t ?: base.t, o?.b ?: base.b)
    }

    const val KB = "Advice notes version 0.3, November 2026. Not yet reviewed by a clinician."
    const val GEN = "This cut-off was chosen for the prototype. It has no clinical reference yet and must be replaced with a published or validated value before real use."
    class Why(val s: String, val b: List<String>)
    private val WHY = mapOf(
        "pd" to Why("Placeholder, needs a study", listOf("Far PD of about 54 to 74 mm is a published range that the clinic still has to confirm.", "The measurement uses a card on the forehead for scale, corrects for the card depth and for the way the eyes turn inward toward the camera, and reports an uncertainty built from named terms.", "Every limit and correction is a placeholder until the clinic fits it from a study. A refusal to give a number is a correct result.")),
        "pupil" to Why("Placeholder, needs validation", listOf("Latency here is the time from the flash to a sustained 4% drop in pupil size, measured from phone video. It is not the onset latency a pupillometer reports.", "The 300 ms line has no clinical source yet. Camera timing limits accuracy to about one frame, roughly 30 to 60 ms.", "Dark irises give too little contrast for a visible-light camera, so the test refuses to read instead of guessing. A result of \"response seen\" never means normal.")),
        "crt" to Why("Convention, needs validation", listOf("WHO emergency triage guidance for children treats a refill time over 3 seconds as a sign of poor circulation. About 2 seconds is a common rule of thumb for adults.", "Cold hands, dim light and finger pressure change the value. Timing by phone has not been validated yet.")),
        "rr" to Why("WHO IMCI", listOf("WHO IMCI chart booklet (2014): fast breathing is 60 or more breaths a minute under 2 months, 50 or more at 2 to 11 months, and 40 or more at 12 to 59 months.", "Count over a full minute while the child is calm. These cut-offs are for children under 5 only, so older people get a recording and no verdict.")),
        "tremor" to Why("No cut-off", listOf("No cut-off is applied. The reading is recorded so you can share it or compare it over time.")),
        "cough" to Why("No cut-off", listOf("No cut-off is applied. The count and timing are recorded for a health worker. The app does not name a disease from a cough.")),
    )
    fun whyOf(t: String): Why = WHY[t] ?: Why("Placeholder", listOf(GEN))

    val REF = mapOf(
        "pd" to Triple("Clinic reference PD (pupillometer or PD ruler)", "mm", true), "crt" to Triple("Stopwatch time", "s", true), "rr" to Triple("Observer count over 60 s", "/min", true), "pupil" to Triple("Reference pupillometer", "ms", true),
        "tremor" to Triple("Reference device", "Hz", true), "gait" to Triple("Clinician balance score", "/100", false),
        "cough" to Triple("Observer cough count", "coughs", true), "spiro" to Triple("Spirometer peak flow", "L/min", false),
    )

    fun sumLines(d: AppData, r: Reading): List<String> {
        val c = get(r.tool)!!; val p = d.person(r.pid); val a = adviceOf(r); val f = d.prefs.fac
        val l = ArrayList<String>()
        l.add("Kipimo screening summary"); l.add("Person: ${p.name} (${Lists.GP[p.g]})"); l.add("Test: ${c.name}")
        l.add("Result: " + if (r.lvl == "fail") "No reading" else "${r.big} ${r.unit}, ${r.lab}")
        l.add("When: ${whenStr(r.ts)}")
        r.q?.let { l.add("Signal quality: $it%") }
        if (r.sym.isNotEmpty()) l.add("Symptoms: ${r.sym.joinToString(", ")}")
        if (r.note.isNotEmpty()) l.add("Note: ${r.note}")
        l.add("Advice: ${a.t}. ${a.b}")
        if (f != null && (f.name.isNotEmpty() || f.phone.isNotEmpty())) l.add("Facility: " + listOf(f.name, f.phone).filter { it.isNotEmpty() }.joinToString(", "))
        l.add("Cut-off: ${c.ref} (${whyOf(r.tool).s})")
        l.add("This is a phone screening, not a lab result or a diagnosis.")
        if (r.tool == "pd") l.add(Disc.line("pd", d.prefs.lang))
        return l
    }
}
