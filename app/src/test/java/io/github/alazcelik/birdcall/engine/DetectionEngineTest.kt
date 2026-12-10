package io.github.alazcelik.birdcall.engine

import io.github.alazcelik.birdcall.data.AppSettings
import io.github.alazcelik.birdcall.data.LocationFilter
import io.github.alazcelik.birdcall.data.NameStyle
import io.github.alazcelik.birdcall.data.TestCatalog
import io.github.alazcelik.birdcall.data.TestCatalog.BALD_IBIS
import io.github.alazcelik.birdcall.data.TestCatalog.CHAFFINCH
import io.github.alazcelik.birdcall.data.TestCatalog.GREAT_TIT
import io.github.alazcelik.birdcall.data.TestCatalog.GUN
import io.github.alazcelik.birdcall.data.TestCatalog.HUMAN
import io.github.alazcelik.birdcall.data.TestCatalog.MUSIC
import io.github.alazcelik.birdcall.data.TestCatalog.TOAD
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppSettingsTest {
    private val catalog = TestCatalog.load()

    @Test
    fun defaults() {
        val s = AppSettings()
        assertEquals(0.5f, s.threshold)
        assertTrue(s.threatenedBoost)
        assertEquals(LocationFilter.MARK, s.locationFilter)
        assertFalse(s.includeOtherAnimals)
        assertTrue(s.logNoise)
        assertEquals(NameStyle.DEVICE_LANGUAGE, s.nameStyle)
    }

    @Test
    fun thresholdForThreatenedSpeciesIsLoweredOnlyWithBoost() {
        val s = AppSettings(threshold = 0.5f)
        assertEquals(0.5f, s.thresholdFor(catalog[CHAFFINCH]), 1e-6f)
        assertEquals(0.3f, s.thresholdFor(catalog[BALD_IBIS]), 1e-6f)
        assertEquals(0.5f, s.copy(threatenedBoost = false).thresholdFor(catalog[BALD_IBIS]), 1e-6f)
    }
}

class DetectionEngineTest {
    private val catalog = TestCatalog.load()
    private val engine = DetectionEngine(catalog)
    private val defaults = AppSettings()

    private fun scores(vararg pairs: Pair<Int, Float>) = FloatArray(catalog.size).also { a ->
        pairs.forEach { (ix, v) -> a[ix] = v }
    }

    private fun Evaluation.ixs() = hits.map { it.species.ix }

    @Test
    fun nothingAboveThresholdGivesNoHits() {
        val e = engine.evaluate(scores(CHAFFINCH to 0.2f, GREAT_TIT to 0.1f), null, defaults)
        assertTrue(e.hits.isEmpty())
        assertFalse(e.humanVoice)
    }

    @Test
    fun thresholdIsRespected() {
        assertTrue(engine.evaluate(scores(CHAFFINCH to 0.49f), null, defaults).hits.isEmpty())
        val e = engine.evaluate(scores(CHAFFINCH to 0.51f), null, defaults)
        assertEquals(listOf(CHAFFINCH), e.ixs())
        val hit = e.hits.single()
        assertEquals(0.51f, hit.confidence)
        assertFalse(hit.possible)
        assertNull(hit.geoProb)
        assertFalse(hit.unusual)
        // A stricter threshold drops it again.
        assertTrue(engine.evaluate(scores(CHAFFINCH to 0.51f), null, defaults.copy(threshold = 0.7f)).hits.isEmpty())
    }

    @Test
    fun threatenedSpeciesLoggedAsPossibleBelowThresholdWithBoost() {
        val e = engine.evaluate(scores(BALD_IBIS to 0.35f), null, defaults)
        val hit = e.hits.single()
        assertEquals(BALD_IBIS, hit.species.ix)
        assertTrue(hit.possible)
    }

    @Test
    fun threatenedSpeciesAboveThresholdIsNotPossible() {
        val hit = engine.evaluate(scores(BALD_IBIS to 0.8f), null, defaults).hits.single()
        assertFalse(hit.possible)
    }

    @Test
    fun threatenedSpeciesBelowLoweredThresholdIsIgnored() {
        assertTrue(engine.evaluate(scores(BALD_IBIS to 0.25f), null, defaults).hits.isEmpty())
    }

    @Test
    fun noBoostMeansNormalThresholdForThreatenedSpecies() {
        val s = defaults.copy(threatenedBoost = false)
        assertTrue(engine.evaluate(scores(BALD_IBIS to 0.35f), null, s).hits.isEmpty())
    }

    @Test
    fun loweredThresholdDoesNotApplyToOrdinaryBirds() {
        assertTrue(engine.evaluate(scores(CHAFFINCH to 0.35f), null, defaults).hits.isEmpty())
    }

    @Test
    fun otherAnimalsExcludedUnlessEnabled() {
        assertTrue(engine.evaluate(scores(TOAD to 0.9f), null, defaults).hits.isEmpty())
        val e = engine.evaluate(scores(TOAD to 0.9f), null, defaults.copy(includeOtherAnimals = true))
        assertEquals(listOf(TOAD), e.ixs())
    }

    @Test
    fun noiseExcludedUnlessLogNoise() {
        val s = scores(GUN to 0.9f, MUSIC to 0.8f)
        assertEquals(listOf(GUN, MUSIC), engine.evaluate(s, null, defaults.copy(logNoise = true)).ixs())
        assertTrue(engine.evaluate(s, null, defaults.copy(logNoise = false, alertThreatSounds = false)).hits.isEmpty())
        // Threat sounds (gunshots, chainsaws) still pass when their alert is on, even with noise logging off.
        assertEquals(listOf(GUN), engine.evaluate(s, null, defaults.copy(logNoise = false, alertThreatSounds = true)).ixs())
    }

    @Test
    fun humanVoiceSetsFlagButIsNeverAHit() {
        val e = engine.evaluate(scores(HUMAN to 0.95f), null, defaults.copy(includeOtherAnimals = true))
        assertTrue(e.humanVoice)
        assertTrue(e.hits.isEmpty())
    }

    @Test
    fun humanVoiceAtThreshold030() {
        assertTrue(engine.evaluate(scores(HUMAN to 0.35f), null, defaults).humanVoice)
        assertFalse(engine.evaluate(scores(HUMAN to 0.2f), null, defaults).humanVoice)
    }

    @Test
    fun humanVoiceDoesNotSuppressBirds() {
        val e = engine.evaluate(scores(HUMAN to 0.9f, CHAFFINCH to 0.7f), null, defaults)
        assertTrue(e.humanVoice)
        assertEquals(listOf(CHAFFINCH), e.ixs())
    }

    @Test
    fun hitsSortedByConfidenceDescending() {
        val e = engine.evaluate(
            scores(CHAFFINCH to 0.6f, GREAT_TIT to 0.9f, BALD_IBIS to 0.4f, GUN to 0.75f),
            null,
            defaults,
        )
        assertEquals(listOf(GREAT_TIT, GUN, CHAFFINCH, BALD_IBIS), e.ixs())
        val conf = e.hits.map { it.confidence }
        assertEquals(conf.sortedDescending(), conf)
    }

    @Test
    fun scoresLongerThanCatalogAreIgnoredSafely() {
        val s = FloatArray(catalog.size + 10) { 0.99f }
        val e = engine.evaluate(s, null, defaults)
        assertTrue(e.hits.all { it.species.ix < catalog.size })
    }

    // geo indices: chaffinch 0, ibis 1, toad 2, great tit 3. Gun/human/music have none.
    private val expected = floatArrayOf(0.5f, 0.01f, 0.4f, 0.02f)

    @Test
    fun markFlagsUnexpectedSpeciesAsUnusual() {
        val e = engine.evaluate(
            scores(CHAFFINCH to 0.8f, GREAT_TIT to 0.7f, GUN to 0.6f),
            expected,
            defaults.copy(locationFilter = LocationFilter.MARK),
        )
        val byIx = e.hits.associateBy { it.species.ix }
        assertEquals(setOf(CHAFFINCH, GREAT_TIT, GUN), byIx.keys)
        assertFalse(byIx.getValue(CHAFFINCH).unusual)
        assertEquals(0.5f, byIx.getValue(CHAFFINCH).geoProb)
        assertTrue(byIx.getValue(GREAT_TIT).unusual)
        assertEquals(0.02f, byIx.getValue(GREAT_TIT).geoProb)
        // No geo index: no probability, never unusual.
        assertNull(byIx.getValue(GUN).geoProb)
        assertFalse(byIx.getValue(GUN).unusual)
    }

    @Test
    fun hideDropsUnexpectedSpecies() {
        val e = engine.evaluate(
            scores(CHAFFINCH to 0.8f, GREAT_TIT to 0.7f, GUN to 0.6f),
            expected,
            defaults.copy(locationFilter = LocationFilter.HIDE),
        )
        assertEquals(listOf(CHAFFINCH, GUN), e.ixs())
        assertTrue(e.hits.none { it.unusual })
    }

    @Test
    fun offKeepsEverythingAndNeverMarksUnusual() {
        val e = engine.evaluate(
            scores(CHAFFINCH to 0.8f, GREAT_TIT to 0.7f),
            expected,
            defaults.copy(locationFilter = LocationFilter.OFF),
        )
        assertEquals(listOf(CHAFFINCH, GREAT_TIT), e.ixs())
        assertTrue(e.hits.none { it.unusual })
        assertEquals(0.02f, e.hits[1].geoProb)
    }

    @Test
    fun withoutExpectedArrayNothingIsUnusualEvenWithHide() {
        val e = engine.evaluate(scores(GREAT_TIT to 0.7f), null, defaults.copy(locationFilter = LocationFilter.HIDE))
        assertEquals(listOf(GREAT_TIT), e.ixs())
        assertFalse(e.hits.single().unusual)
    }

    @Test
    fun geoIndexOutsideExpectedArrayIsTreatedAsUnknown() {
        val e = engine.evaluate(scores(GREAT_TIT to 0.7f), floatArrayOf(0.5f), defaults.copy(locationFilter = LocationFilter.HIDE))
        val hit = e.hits.single()
        assertNull(hit.geoProb)
        assertFalse(hit.unusual)
    }

    @Test
    fun threatenedUnexpectedSpeciesIsPossibleAndUnusual() {
        val hit = engine.evaluate(scores(BALD_IBIS to 0.4f), expected, defaults).hits.single()
        assertTrue(hit.possible)
        assertTrue(hit.unusual)
    }
}

class EncounterMergerTest {
    private val catalog = TestCatalog.load()

    private fun hit(ix: Int, conf: Float) = Hit(catalog[ix], conf, possible = false, geoProb = null, unusual = false)

    @Test
    fun firstHitCreates() {
        val m = EncounterMerger()
        val a = m.onHit(hit(CHAFFINCH, 0.6f), 0)
        assertTrue(a is EncounterMerger.Action.Create)
        assertEquals(CHAFFINCH, (a as EncounterMerger.Action.Create).hit.species.ix)
    }

    @Test
    fun neverExtendsBeforeCreatedIsCalled() {
        val m = EncounterMerger()
        m.onHit(hit(CHAFFINCH, 0.6f), 0)
        assertTrue(m.onHit(hit(CHAFFINCH, 0.7f), 1_000) is EncounterMerger.Action.Create)
        assertTrue(m.onHit(hit(CHAFFINCH, 0.7f), 2_000) is EncounterMerger.Action.Create)
    }

    @Test
    fun extendsWithinGapAndTracksBestConfidence() {
        val m = EncounterMerger(gapMs = 30_000)
        m.onHit(hit(CHAFFINCH, 0.6f), 0)
        m.created(CHAFFINCH, 42)

        val better = m.onHit(hit(CHAFFINCH, 0.8f), 3_000)
        assertEquals(EncounterMerger.Action.Extend(42, hit(CHAFFINCH, 0.8f), better = true), better)

        val worse = m.onHit(hit(CHAFFINCH, 0.7f), 6_000) as EncounterMerger.Action.Extend
        assertEquals(42L, worse.entryId)
        assertFalse(worse.better) // 0.7 < best 0.8

        val equal = m.onHit(hit(CHAFFINCH, 0.8f), 9_000) as EncounterMerger.Action.Extend
        assertFalse(equal.better)

        val best = m.onHit(hit(CHAFFINCH, 0.9f), 12_000) as EncounterMerger.Action.Extend
        assertTrue(best.better)
    }

    @Test
    fun gapIsMeasuredFromLastHit() {
        val m = EncounterMerger(gapMs = 30_000)
        m.onHit(hit(CHAFFINCH, 0.6f), 0)
        m.created(CHAFFINCH, 1)
        // Each hit is within 30 s of the previous one, so the encounter keeps going past 30 s total.
        assertTrue(m.onHit(hit(CHAFFINCH, 0.6f), 25_000) is EncounterMerger.Action.Extend)
        assertTrue(m.onHit(hit(CHAFFINCH, 0.6f), 50_000) is EncounterMerger.Action.Extend)
        assertTrue(m.onHit(hit(CHAFFINCH, 0.6f), 80_000) is EncounterMerger.Action.Extend) // exactly gap
    }

    @Test
    fun afterGapCreatesAgain() {
        val m = EncounterMerger(gapMs = 30_000)
        m.onHit(hit(CHAFFINCH, 0.6f), 0)
        m.created(CHAFFINCH, 1)
        assertTrue(m.onHit(hit(CHAFFINCH, 0.6f), 30_001) is EncounterMerger.Action.Create)
        // The new encounter waits for its own id.
        assertTrue(m.onHit(hit(CHAFFINCH, 0.6f), 31_000) is EncounterMerger.Action.Create)
        m.created(CHAFFINCH, 2)
        val ext = m.onHit(hit(CHAFFINCH, 0.6f), 32_000) as EncounterMerger.Action.Extend
        assertEquals(2L, ext.entryId)
    }

    @Test
    fun differentSpeciesAreIndependent() {
        val m = EncounterMerger()
        m.onHit(hit(CHAFFINCH, 0.6f), 0)
        m.created(CHAFFINCH, 1)
        assertTrue(m.onHit(hit(GREAT_TIT, 0.6f), 1_000) is EncounterMerger.Action.Create)
        m.created(GREAT_TIT, 2)
        assertEquals(1L, (m.onHit(hit(CHAFFINCH, 0.6f), 2_000) as EncounterMerger.Action.Extend).entryId)
        assertEquals(2L, (m.onHit(hit(GREAT_TIT, 0.6f), 2_000) as EncounterMerger.Action.Extend).entryId)
    }

    @Test
    fun createdForUnknownSpeciesIsIgnored() {
        val m = EncounterMerger()
        m.created(CHAFFINCH, 5)
        assertTrue(m.onHit(hit(CHAFFINCH, 0.6f), 0) is EncounterMerger.Action.Create)
    }

    @Test
    fun resetForgetsOpenEncounters() {
        val m = EncounterMerger()
        m.onHit(hit(CHAFFINCH, 0.6f), 0)
        m.created(CHAFFINCH, 1)
        m.reset()
        assertTrue(m.onHit(hit(CHAFFINCH, 0.6f), 1_000) is EncounterMerger.Action.Create)
    }
}
