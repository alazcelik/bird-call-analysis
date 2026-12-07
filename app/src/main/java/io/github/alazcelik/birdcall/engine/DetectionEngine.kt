package io.github.alazcelik.birdcall.engine

import io.github.alazcelik.birdcall.data.AppSettings
import io.github.alazcelik.birdcall.data.LocationFilter
import io.github.alazcelik.birdcall.data.SoundGroup
import io.github.alazcelik.birdcall.data.Species
import io.github.alazcelik.birdcall.data.SpeciesCatalog
import io.github.alazcelik.birdcall.ml.SpeciesModels

data class Hit(
    val species: Species,
    val confidence: Float,
    /** Logged only thanks to the lower threatened-species threshold. */
    val possible: Boolean,
    val geoProb: Float?,
    val unusual: Boolean,
)

data class Evaluation(val hits: List<Hit>, val humanVoice: Boolean)

/** Decides which model outputs become log records. Pure logic: no Android, easy to test. */
class DetectionEngine(private val catalog: SpeciesCatalog) {

    fun evaluate(scores: FloatArray, expected: FloatArray?, s: AppSettings): Evaluation {
        var human = false
        val hits = ArrayList<Hit>()
        val n = minOf(scores.size, catalog.size)
        for (ix in 0 until n) {
            val score = scores[ix]
            if (ix == catalog.humanIx) { if (score >= HUMAN_VOICE) human = true; continue }
            if (score < s.threshold * 0.6f) continue // cheap early exit for the 99.9 % of classes
            val sp = catalog[ix]
            when (sp.group) {
                SoundGroup.HUMAN -> continue
                SoundGroup.AMPHIBIAN, SoundGroup.INSECT, SoundGroup.MAMMAL -> if (!s.includeOtherAnimals) continue
                SoundGroup.NOISE -> if (!s.logNoise && !(s.alertThreatSounds && sp.isThreatSound)) continue
                SoundGroup.BIRD -> {}
            }
            if (score < s.thresholdFor(sp)) continue
            val geo = if (expected != null && sp.geoIx in expected.indices) expected[sp.geoIx] else null
            var unusual = geo != null && geo < SpeciesModels.EXPECTED_MIN
            when (s.locationFilter) {
                LocationFilter.OFF -> unusual = false
                LocationFilter.HIDE -> if (unusual) continue
                LocationFilter.MARK -> {}
            }
            hits += Hit(sp, score, possible = score < s.threshold, geoProb = geo, unusual = unusual)
        }
        hits.sortByDescending { it.confidence }
        return Evaluation(hits, human)
    }

    companion object {
        const val HUMAN_VOICE = 0.3f
    }
}

/**
 * Groups repeated detections of the same species into one log record (an "encounter"),
 * so a bird singing for ten minutes is one row with a call count, not 400 rows.
 */
class EncounterMerger(private val gapMs: Long = 30_000) {
    sealed interface Action {
        data class Create(val hit: Hit) : Action
        data class Extend(val entryId: Long, val hit: Hit, val better: Boolean) : Action
    }

    private data class Open(var entryId: Long, var lastMs: Long, var best: Float)

    private val open = HashMap<Int, Open>()

    fun onHit(hit: Hit, nowMs: Long): Action {
        val o = open[hit.species.ix]
        return if (o != null && nowMs - o.lastMs <= gapMs && o.entryId > 0) {
            o.lastMs = nowMs
            val better = hit.confidence > o.best
            if (better) o.best = hit.confidence
            Action.Extend(o.entryId, hit, better)
        } else {
            open[hit.species.ix] = Open(-1, nowMs, hit.confidence)
            Action.Create(hit)
        }
    }

    /** Must be called after a [Action.Create] was stored, with the new row id. */
    fun created(speciesIx: Int, entryId: Long) {
        open[speciesIx]?.entryId = entryId
    }

    /** The record was deleted while the bird was still calling: start a fresh one next time. */
    fun forget(speciesIx: Int) { open.remove(speciesIx) }

    fun reset() = open.clear()
}
