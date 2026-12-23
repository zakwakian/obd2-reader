package com.obdreader.app.obd

import java.util.Locale

/** What came back when the car was asked for its codes (service 03, 07 or 0A). */
data class DtcRead(
    val codes: List<String>,
    val outcome: Outcome,
    /** False when a module's answer said it had more codes than came through. */
    val complete: Boolean = true,
) {
    enum class Outcome {
        /** At least one module answered, with codes or with "none". */
        ANSWERED,
        /** Nobody answered (NO DATA). Older cars may do this when they have no codes. */
        SILENT,
        /** The adapter reported an error, or the car refused, so nothing is known. */
        FAILED,
    }

    companion object {
        /** For a reply with no answer in it. */
        fun unanswered(lines: List<String>) = DtcRead(
            emptyList(),
            if (ElmParser.errorIn(lines)?.uppercase(Locale.US)?.contains("NO DATA") == true) Outcome.SILENT else Outcome.FAILED,
        )
    }
}

/**
 * What the app says about a code read, the same on the phone, in the car and in the code report:
 * "no codes" only when the car said so, and the check-engine light only as the car reports it.
 */
data class CodeStatus(
    val stored: Int,
    val pending: Int,
    /** The check-engine light as the car reports it (service 01 PID 01); null when it didn't say. */
    val lightOn: Boolean?,
    val told: Told = Told.YES,
    /** False when the car didn't answer the request for pending codes. */
    val pendingRead: Boolean = true,
    /** False when some of a module's codes didn't come through. */
    val complete: Boolean = true,
) {
    /** Whether the car really said what stored codes it has. */
    enum class Told {
        YES,
        /** An older car that stayed silent, which usually means it has none. */
        SILENT,
        /** The read failed: nothing can be said about its codes. */
        NO,
    }

    enum class Look { ATTENTION, ALL_CLEAR, PLAIN }

    private val total get() = stored + pending

    val title: String get() = when {
        total > 0 -> if (total == 1) "1 trouble code" else "$total trouble codes"
        !complete -> "Some codes didn't come through"
        lightOn == true -> "Check-engine light on"
        told == Told.SILENT -> "No codes reported"
        !pendingRead -> "No stored codes"
        else -> "No trouble codes"
    }

    /** The title where it stands alone in place of the list of codes, as on Android Auto. */
    val titleAlone: String get() = if (total == 0 && complete && lightOn == true) "$title, but no codes came back" else title

    val detail: String get() = when {
        total == 0 && !complete -> "The car started sending codes, but not all of them arrived. Read them again."
        total == 0 && lightOn == true -> "The car says the light is on but gave no codes. Read them again, or try Codes from other modules, under Deeper checks."
        total == 0 && told == Told.SILENT -> "The car had nothing to report. Older cars often stay silent when they have no codes."
        total == 0 && !pendingRead -> "The engine computer has no stored faults. It didn't answer about pending ones."
        total == 0 -> "The engine computer has no stored or pending faults."
        else -> (when {
            stored == 1 && lightOn == true -> "A stored code is keeping the check-engine light on."
            stored > 0 && lightOn == true -> "Stored codes are keeping the check-engine light on."
            stored > 0 && lightOn == false -> "The check-engine light is off. A code can stay stored for a while after its fault has gone."
            stored > 0 -> "Stored in the car's computer."
            lightOn == true -> "Pending codes only, but the check-engine light is on."
            lightOn == false -> "Pending codes only, so the light isn't on yet."
            else -> "Pending codes only, not yet confirmed."
        }) + if (complete) "" else " Some codes didn't come through, so read them again."
    }

    val look: Look get() = when {
        lightShown -> Look.ATTENTION
        total == 0 && complete && told == Told.YES && pendingRead -> Look.ALL_CLEAR
        else -> Look.PLAIN
    }

    /** Whether a dashboard's engine light is lit: as the car reports it, or for a stored code when it doesn't say. */
    val lightShown: Boolean get() = lightOn ?: (stored > 0)

    companion object {
        /** Added to a failed read's message when codes from an earlier one are still listed under it. */
        const val EARLIER_CODES = "The codes below are from the last time they were read."

        /** The words beside one code. */
        fun label(pending: Boolean, lightOn: Boolean?): String = when {
            pending -> "Pending, not yet confirmed"
            lightOn == true -> "Stored, check-engine light on"
            lightOn == false -> "Stored, check-engine light off"
            else -> "Stored"
        }

        /**
         * Whether [stored] can be believed. A car that stays silent has no codes if its engine computer
         * also counts none ([Readiness.codeCount]); without that count, only an older (non-CAN) car's
         * silence is taken to mean none, because CAN cars answer even when they have nothing.
         */
        fun told(stored: DtcRead, readiness: Readiness?, isCan: Boolean): Told = when (stored.outcome) {
            DtcRead.Outcome.ANSWERED -> Told.YES
            DtcRead.Outcome.FAILED -> Told.NO
            DtcRead.Outcome.SILENT -> when {
                readiness != null -> if (readiness.codeCount == 0) Told.YES else Told.NO
                isCan -> Told.NO
                else -> Told.SILENT
            }
        }
    }
}
