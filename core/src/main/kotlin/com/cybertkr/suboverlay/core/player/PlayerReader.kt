package com.cybertkr.suboverlay.core.player

import kotlin.math.abs

/** Where a playback position reading came from, with its base confidence and time resolution. */
enum class PositionSource(val baseConfidence: Double, val resolutionMs: Long) {
    /** Range of the node whose id ends with "seekbar" (any case). */
    ID_RANGE(0.95, 250),
    /** Range of the widest horizontal slider with a plausible media duration. */
    GENERIC_RANGE(0.80, 250),
    /** Spoken state text such as "16 minutes 8 seconds of 24 minutes 36 seconds". */
    SPOKEN_STATE(0.60, 1000),
    /** Duration minus the "time remaining" label. */
    REMAINING_TEXT(0.50, 1000),
}

data class PositionCandidate(val source: PositionSource, val positionMs: Long, val durationMs: Long)

enum class PlayIndicator { PLAYING, PAUSED, UNKNOWN }

data class PlayerObservation(
    /** The Netflix player screen is showing (controls visible or not). */
    val playerPresent: Boolean,
    /** Playback controls are on screen. */
    val controlsVisible: Boolean,
    val positionMs: Long?,
    val durationMs: Long?,
    /** 0..1; combined confidence of the agreeing candidates. */
    val confidence: Double,
    val source: PositionSource?,
    /** Candidates that agreed with the chosen reading (including itself). */
    val agreeing: Int,
    /** Candidates that disagreed with the chosen reading. */
    val conflicting: Int,
    val candidates: List<PositionCandidate>,
    val playIndicator: PlayIndicator,
    val speed: Double?,
    /** Opaque hash of the episode title; the title itself is never kept. */
    val titleKey: String?,
) {
    companion object {
        val ABSENT = PlayerObservation(
            false, false, null, null, 0.0, null, 0, 0, emptyList(), PlayIndicator.UNKNOWN, null, null
        )
    }
}

/**
 * Extracts playback information from a snapshot of the Netflix player using
 * several independent strategies and cross-validates them.
 */
object PlayerReader {
    const val MIN_DURATION_MS = 60_000L
    const val MAX_DURATION_MS = 6 * 3_600_000L

    /** Readings agree when within both resolutions plus this allowance for sampling skew. */
    private const val AGREEMENT_SLACK_MS = 1_000L
    private const val DURATION_AGREEMENT_MS = 2_000L

    private val EXCLUDED_SLIDER_IDS = listOf("brightness", "volume", "sound", "audio")
    private val SPEED = Regex("""(\d+(?:[.,]\d+)?)\s*[x×]""", RegexOption.IGNORE_CASE)

    fun read(root: UiNode?): PlayerObservation {
        if (root == null) return PlayerObservation.ABSENT
        val nodes = root.walk().toList()

        val candidates = ArrayList<PositionCandidate>()
        val idSeek = nodes.firstOrNull { it.shortId?.endsWith("seekbar", ignoreCase = true) == true && isVisible(it) }
        idSeek?.range?.let { r -> rangeCandidate(r, PositionSource.ID_RANGE)?.let(candidates::add) }

        val generic = nodes.asSequence()
            .filter { it !== idSeek && it.range != null && isVisible(it) }
            .filter { it.bounds.width >= it.bounds.height * 3 }
            .filter { n -> EXCLUDED_SLIDER_IDS.none { n.shortId?.contains(it, ignoreCase = true) == true } }
            .mapNotNull { n -> rangeCandidate(n.range!!, PositionSource.GENERIC_RANGE)?.let { n to it } }
            .maxByOrNull { it.first.bounds.width }
        generic?.let { candidates.add(it.second) }

        val seekNode = idSeek ?: generic?.first
        spokenCandidate(seekNode, nodes)?.let(candidates::add)

        val knownDuration = candidates.firstOrNull()?.durationMs
        remainingCandidate(nodes, knownDuration)?.let(candidates::add)

        val indicator = playIndicator(nodes)
        val controlsVisible = candidates.isNotEmpty() || indicator != PlayIndicator.UNKNOWN || seekNode != null
        val playerPresent = controlsVisible || nodes.any { isPlayerMarker(it) }

        val fused = fuse(candidates)
        return PlayerObservation(
            playerPresent = playerPresent,
            controlsVisible = controlsVisible,
            positionMs = fused?.chosen?.positionMs,
            durationMs = fused?.chosen?.durationMs,
            confidence = fused?.confidence ?: 0.0,
            source = fused?.chosen?.source,
            agreeing = fused?.agreeing ?: 0,
            conflicting = fused?.conflicting ?: 0,
            candidates = candidates,
            playIndicator = indicator,
            speed = speed(nodes),
            titleKey = titleKey(nodes),
        )
    }

    private fun isVisible(n: UiNode) = n.bounds.width > 0 && n.bounds.height > 0

    private fun isPlayerMarker(n: UiNode): Boolean {
        val id = n.shortId ?: return false
        return id.startsWith("player", ignoreCase = true) ||
            id.equals("playPauseButtonTestTag", ignoreCase = true)
    }

    private fun rangeCandidate(r: RangeValue, source: PositionSource): PositionCandidate? {
        val total = (r.max - r.min).toLong()
        val pos = (r.current - r.min).toLong()
        if (total !in MIN_DURATION_MS..MAX_DURATION_MS) return null
        if (pos < 0 || pos > total) return null
        return PositionCandidate(source, pos, total)
    }

    private fun spokenCandidate(seekNode: UiNode?, nodes: List<UiNode>): PositionCandidate? {
        val preferred = listOfNotNull(seekNode?.stateDesc, seekNode?.contentDesc)
        val phrases = preferred + nodes.asSequence()
            .flatMap { sequenceOf(it.stateDesc, it.contentDesc) }
            .filterNotNull()
            .filter { it.contains(" of ", ignoreCase = true) }
        for (p in phrases) {
            val (pos, total) = SpokenTime.positionOf(p) ?: continue
            if (total in MIN_DURATION_MS..MAX_DURATION_MS) {
                return PositionCandidate(PositionSource.SPOKEN_STATE, pos, total)
            }
        }
        return null
    }

    private fun remainingCandidate(nodes: List<UiNode>, durationMs: Long?): PositionCandidate? {
        durationMs ?: return null
        for (n in nodes) {
            val desc = n.contentDesc.orEmpty()
            val text = n.text.orEmpty()
            val remaining = when {
                desc.contains("remaining", ignoreCase = true) -> SpokenTime.durationMs(desc)
                text.trim().startsWith("-") -> SpokenTime.durationMs(text)
                else -> null
            } ?: continue
            if (remaining in 0..durationMs) {
                return PositionCandidate(PositionSource.REMAINING_TEXT, durationMs - remaining, durationMs)
            }
        }
        return null
    }

    private fun playIndicator(nodes: List<UiNode>): PlayIndicator {
        for (n in nodes) {
            if (!isVisible(n)) continue
            val id = n.shortId.orEmpty()
            if (id.equals("playButtonTestTag", ignoreCase = true)) return PlayIndicator.PAUSED
            if (id.equals("pauseButtonTestTag", ignoreCase = true)) return PlayIndicator.PLAYING
        }
        for (n in nodes) {
            if (!isVisible(n)) continue
            if (n.className?.endsWith("Button") != true) continue
            when (n.contentDesc?.trim()?.lowercase()) {
                "play" -> return PlayIndicator.PAUSED
                "pause" -> return PlayIndicator.PLAYING
            }
        }
        return PlayIndicator.UNKNOWN
    }

    private fun speed(nodes: List<UiNode>): Double? {
        for (n in nodes) {
            val label = listOfNotNull(n.text, n.contentDesc).firstOrNull { it.contains("speed", ignoreCase = true) }
                ?: continue
            val m = SPEED.find(label) ?: continue
            val v = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: continue
            if (v in 0.25..4.0) return v
        }
        return null
    }

    private fun titleKey(nodes: List<UiNode>): String? {
        val n = nodes.firstOrNull { it.shortId?.contains("TopBarTitle", ignoreCase = true) == true } ?: return null
        val t = (n.text?.takeIf { it.isNotBlank() } ?: n.contentDesc)?.trim()
        if (t.isNullOrEmpty()) return null
        return Integer.toHexString(t.hashCode())
    }

    private class Fused(val chosen: PositionCandidate, val confidence: Double, val agreeing: Int, val conflicting: Int)

    /** Picks the reading backed by the most confidence among mutually agreeing candidates. */
    private fun fuse(cands: List<PositionCandidate>): Fused? {
        if (cands.isEmpty()) return null
        var best: Fused? = null
        var bestSupport = -1.0
        for (anchor in cands) {
            val cluster = cands.filter { agrees(anchor, it) }
            val support = cluster.sumOf { it.source.baseConfidence }
            if (support > bestSupport + 1e-9) {
                val chosen = cluster.maxBy { it.source.baseConfidence }
                val miss = cluster.fold(1.0) { acc, c -> acc * (1 - c.source.baseConfidence) }
                best = Fused(chosen, 1 - miss, cluster.size, cands.size - cluster.size)
                bestSupport = support
            }
        }
        return best
    }

    private fun agrees(a: PositionCandidate, b: PositionCandidate): Boolean {
        val tol = a.source.resolutionMs + b.source.resolutionMs + AGREEMENT_SLACK_MS
        return abs(a.positionMs - b.positionMs) <= tol && abs(a.durationMs - b.durationMs) <= DURATION_AGREEMENT_MS
    }
}
