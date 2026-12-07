package io.github.alazcelik.birdcall.data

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
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

class IucnTest {
    @Test
    fun parseKnownCodesIgnoringCaseAndWhitespace() {
        assertEquals(Iucn.CR, Iucn.parse("CR"))
        assertEquals(Iucn.EN, Iucn.parse(" en "))
        assertEquals(Iucn.LC, Iucn.parse("lc"))
        Iucn.entries.forEach { assertEquals(it, Iucn.parse(it.code)) }
    }

    @Test
    fun parseUnknownIsNotEvaluated() {
        assertEquals(Iucn.NE, Iucn.parse(null))
        assertEquals(Iucn.NE, Iucn.parse(""))
        assertEquals(Iucn.NE, Iucn.parse("XX"))
        assertEquals(Iucn.NE, Iucn.parse("Critically Endangered"))
    }

    @Test
    fun onlyCrEnVuAndEwAreThreatened() {
        val threatened = Iucn.entries.filter { it.isThreatened }.toSet()
        assertEquals(setOf(Iucn.CR, Iucn.EN, Iucn.VU, Iucn.EW), threatened)
    }
}

class SpeciesCatalogTest {
    private val tr = Locale("tr", "TR")

    @Test
    fun loadsAllRowsInIxOrder() {
        val c = TestCatalog.load()
        assertEquals(7, c.size)
        c.all.forEachIndexed { i, s -> assertEquals(i, s.ix) }
        assertEquals("Fringilla coelebs", c[CHAFFINCH].scientific)
        assertEquals("BN00002", c[BALD_IBIS].birdnetId)
        assertEquals("Common Chaffinch", c[CHAFFINCH].commonEn)
    }

    @Test
    fun turkishLocalePicksTurkishNames() {
        val c = TestCatalog.load(tr, NameStyle.DEVICE_LANGUAGE)
        assertEquals("İspinoz", c[CHAFFINCH].displayName)
        assertEquals("Kelaynak", c[BALD_IBIS].displayName)
        assertEquals("Silah", c[GUN].displayName)
    }

    @Test
    fun missingTurkishNameFallsBackToEnglish() {
        val c = TestCatalog.load(tr, NameStyle.DEVICE_LANGUAGE)
        assertNull(c[GREAT_TIT].localName)
        assertEquals("Great Tit", c[GREAT_TIT].displayName)
    }

    @Test
    fun englishLocaleUsesEnglishColumn() {
        val c = TestCatalog.load(Locale.US, NameStyle.DEVICE_LANGUAGE)
        assertEquals("Common Chaffinch", c[CHAFFINCH].displayName)
        assertEquals("Great Tit, Eurasian", c[GREAT_TIT].displayName)
    }

    @Test
    fun englishStyleIgnoresDeviceLanguage() {
        val c = TestCatalog.load(tr, NameStyle.ENGLISH)
        assertNull(c[CHAFFINCH].localName)
        assertEquals("Common Chaffinch", c[CHAFFINCH].displayName)
        assertEquals("Gun", c[GUN].displayName)
    }

    @Test
    fun unsupportedLanguageFallsBackToCommonName() {
        val c = TestCatalog.load(Locale.JAPANESE, NameStyle.DEVICE_LANGUAGE)
        assertNull(c[CHAFFINCH].localName)
        assertEquals("Common Chaffinch", c[CHAFFINCH].displayName)
    }

    @Test
    fun scientificStyleUsesScientificNamesExceptForSounds() {
        val c = TestCatalog.load(tr, NameStyle.SCIENTIFIC)
        assertEquals("Fringilla coelebs", c[CHAFFINCH].displayName)
        assertEquals("Bufo bufo", c[TOAD].displayName)
        assertEquals("Homo sapiens", c[HUMAN].displayName)
        assertNull(c[GUN].localName)
        assertEquals("Gun", c[GUN].displayName)
    }

    @Test
    fun taxonGroupsMapToSoundGroups() {
        val c = TestCatalog.load()
        assertEquals(SoundGroup.BIRD, c[CHAFFINCH].group)
        assertEquals(SoundGroup.BIRD, c[BALD_IBIS].group)
        assertEquals(SoundGroup.AMPHIBIAN, c[TOAD].group)
        assertEquals(SoundGroup.HUMAN, c[HUMAN].group)
        assertEquals(SoundGroup.NOISE, c[GUN].group)
        assertEquals(SoundGroup.NOISE, c[MUSIC].group)
        assertTrue(SoundGroup.AMPHIBIAN.isAnimal)
        assertFalse(SoundGroup.HUMAN.isAnimal)
        assertFalse(SoundGroup.NOISE.isAnimal)
    }

    @Test
    fun humanIxPointsAtHomoSapiens() {
        assertEquals(HUMAN, TestCatalog.load().humanIx)
    }

    @Test
    fun geoIxIsMinusOneWhenEmpty() {
        val c = TestCatalog.load()
        assertEquals(0, c[CHAFFINCH].geoIx)
        assertEquals(3, c[GREAT_TIT].geoIx)
        assertEquals(-1, c[HUMAN].geoIx)
        assertEquals(-1, c[GUN].geoIx)
        assertEquals(-1, c[MUSIC].geoIx)
    }

    @Test
    fun iucnStatusComesFromSecondCsvForAnimalsOnly() {
        val c = TestCatalog.load()
        assertEquals(Iucn.LC, c[CHAFFINCH].iucn)
        assertEquals(Iucn.EN, c[BALD_IBIS].iucn)
        assertTrue(c[BALD_IBIS].iucn.isThreatened)
        assertEquals(Iucn.LC, c[TOAD].iucn)
        assertEquals(Iucn.NE, c[GREAT_TIT].iucn) // not in the IUCN file
        assertEquals(Iucn.NE, c[HUMAN].iucn) // only animals get a status
        assertEquals(Iucn.NE, c[GUN].iucn)
    }

    @Test
    fun withoutIucnFileEverythingIsNotEvaluated() {
        assertTrue(TestCatalog.load(withIucn = false).all.all { it.iucn == Iucn.NE })
    }

    @Test
    fun threatSounds() {
        val c = TestCatalog.load()
        assertTrue(c[GUN].isThreatSound)
        assertFalse(c[MUSIC].isThreatSound)
        assertFalse(c[CHAFFINCH].isThreatSound)
    }

    @Test
    fun lookupByScientificName() {
        val c = TestCatalog.load()
        assertSame(c[BALD_IBIS], c.byScientificName("Geronticus eremita"))
        assertNull(c.byScientificName("Nonexistent species"))
    }

    @Test(expected = IllegalStateException::class)
    fun missingColumnIsAnError() {
        SpeciesCatalog.load("ix,scientific_name\n0,X\n".byteInputStream(), null, Locale.ENGLISH, NameStyle.ENGLISH)
    }

    @Test(expected = IllegalArgumentException::class)
    fun nonContiguousIxIsAnError() {
        val labels = TestCatalog.LABELS.replace("\n6,BN00007", "\n9,BN00007")
        SpeciesCatalog.load(labels.byteInputStream(), null, Locale.ENGLISH, NameStyle.ENGLISH)
    }

    @Test
    fun bundledIucnFileParses() {
        val dir = System.getProperty("assetsDir") ?: return
        val f = File(dir, "iucn_status.csv")
        if (!f.exists()) return
        val c = SpeciesCatalog.load(TestCatalog.LABELS.byteInputStream(), f.inputStream(), Locale.ENGLISH, NameStyle.ENGLISH)
        assertEquals(Iucn.LC, c[CHAFFINCH].iucn)
        assertTrue("Northern Bald Ibis should be threatened, was ${c[BALD_IBIS].iucn}", c[BALD_IBIS].iucn.isThreatened)
    }
}
