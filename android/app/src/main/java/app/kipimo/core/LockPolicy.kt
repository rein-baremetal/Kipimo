package app.kipimo.core

import java.text.Normalizer

/** Pure rules for the app lock, kept apart from Android so they can be tested on a computer. */
object LockPolicy {
    /** Choices for "lock after leaving the app", in seconds. 0 locks at once. */
    val AFTER = listOf(0, 30, 60, 300)

    /** 3 free tries, then 30 s, 1 min, 5 min, 15 min, 1 h. Same schedule as the cycle store. */
    fun delayFor(fails: Int): Long = when { fails < 3 -> 0L; fails == 3 -> 30_000L; fails == 4 -> 60_000L; fails == 5 -> 300_000L; fails == 6 -> 900_000L; else -> 3_600_000L }

    /** A recovery word is compared without regard to case, accents form or extra spaces, so it is easy to type again on a different keyboard. */
    fun normWord(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFKC).trim().lowercase().replace(Regex("\\s+"), " ")

    private val WEAK = setOf("password", "kipimo", "123456", "12345678", "qwerty", "000000", "111111", "asdfgh", "nenosiri", "recovery")

    /** Returns a message (English key for translation) when the word is not acceptable, or null when it is fine. */
    fun wordProblem(word: String, pin: String?): String? {
        val w = normWord(word)
        if (w.length < 6) return "Use at least 6 characters. A word or short phrase you will remember."
        if (w.length > 64) return "Use at most 64 characters."
        if (w.toSet().size < 3) return "Choose something less repetitive."
        if (w in WEAK) return "That is too easy to guess. Choose another."
        if (pin != null && w == pin) return "The recovery word must be different from the PIN."
        return null
    }

    /** Whether the PIN is acceptable: 4 to 6 digits, not all the same and not a straight run. */
    fun pinProblem(pin: String): String? {
        if (pin.length !in 4..6 || !pin.all { it in '0'..'9' }) return "Use 4 to 6 digits"
        if (pin.toSet().size == 1) return "Choose a PIN that is not one repeated digit"
        val up = pin.zipWithNext().all { (a, b) -> b - a == 1 }; val down = pin.zipWithNext().all { (a, b) -> a - b == 1 }
        if (up || down) return "Choose a PIN that is not a straight run of digits"
        return null
    }

    /** True when the phone has been in the background long enough that the app must be unlocked again. */
    fun mustLock(enabled: Boolean, awayMs: Long, afterSec: Int): Boolean = enabled && awayMs >= afterSec * 1000L
}
