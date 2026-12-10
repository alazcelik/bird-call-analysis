package io.github.alazcelik.birdcall.data

import java.io.InputStream
import java.util.Locale

/** IUCN Red List category, with the official Red List colours. */
enum class Iucn(val code: String, val label: String, val color: Long, val onColor: Long) {
    EX("EX", "Extinct", 0xFF000000, 0xFFFFFFFF),
    EW("EW", "Extinct in the Wild", 0xFF542344, 0xFFFFFFFF),
    CR("CR", "Critically Endangered", 0xFFD81E05, 0xFFFFFFFF),
    EN("EN", "Endangered", 0xFFFC7F3F, 0xFF1A1A1A),
    VU("VU", "Vulnerable", 0xFFF9E814, 0xFF1A1A1A),
    NT("NT", "Near Threatened", 0xFFCCE226, 0xFF1A1A1A),
    LC("LC", "Least Concern", 0xFF60C659, 0xFF1A1A1A),
    DD("DD", "Data Deficient", 0xFFD1D1C6, 0xFF1A1A1A),
    NE("NE", "Not Evaluated", 0xFFE4E4DE, 0xFF1A1A1A);

    /** CR, EN and VU are "threatened" in IUCN terms (EW counts too: wild birds would be remarkable). */
    val isThreatened: Boolean get() = this == CR || this == EN || this == VU || this == EW

    companion object {
        fun parse(code: String?): Iucn = entries.firstOrNull { it.code == code?.trim()?.uppercase() } ?: NE
    }
}

enum class SoundGroup(val label: String) {
    BIRD("Bird"),
    AMPHIBIAN("Amphibian"),
    INSECT("Insect"),
    MAMMAL("Mammal"),
    HUMAN("Human voice"),
    NOISE("Noise"),
    ;

    val isAnimal: Boolean get() = this == BIRD || this == AMPHIBIAN || this == INSECT || this == MAMMAL
}

data class Species(
    val ix: Int,
    val birdnetId: String,
    val scientific: String,
    val commonEn: String,
    val localName: String?,
    val group: SoundGroup,
    val geoIx: Int,
    val iucn: Iucn,
) {
    val displayName: String get() = localName?.takeIf { it.isNotBlank() } ?: commonEn

    /** Sounds that usually mean a direct threat to wildlife (poaching, logging, fire). */
    val isThreatSound: Boolean get() = group == SoundGroup.NOISE && commonEn in THREAT_SOUNDS

    companion object {
        val THREAT_SOUNDS = setOf("Gun", "Chainsaw", "Explosion", "Fire", "Fireworks", "Sawing")
    }
}

enum class NameStyle { DEVICE_LANGUAGE, ENGLISH, SCIENTIFIC }

/** All classes the audio model can output, in model output order. */
class SpeciesCatalog(val all: List<Species>) {
    val humanIx: Int = all.firstOrNull { it.group == SoundGroup.HUMAN }?.ix ?: -1
    private val byScientific = all.associateBy { it.scientific }

    operator fun get(ix: Int): Species = all[ix]
    fun byScientificName(name: String): Species? = byScientific[name]
    val size: Int get() = all.size

    companion object {
        /**
         * @param labels the model's labels CSV.
         * @param iucn CSV with columns scientific_name, iucn.
         */
        fun load(labels: InputStream, iucn: InputStream?, locale: Locale, style: NameStyle): SpeciesCatalog {
            val status = HashMap<String, Iucn>()
            if (iucn != null) {
                val rows = Csv.read(iucn.bufferedReader(Charsets.UTF_8))
                rows.drop(1).forEach { if (it.size >= 2) status[it[0]] = Iucn.parse(it[1]) }
            }
            val rows = Csv.read(labels.bufferedReader(Charsets.UTF_8))
            val header = rows.first()
            val col = header.withIndex().associate { it.value to it.index }
            fun idx(name: String) = col[name] ?: error("labels.csv missing column $name")
            val cIx = idx("ix")
            val cId = idx("birdnet_id")
            val cSci = idx("scientific_name")
            val cCommon = idx("common_name")
            val cGroup = idx("taxon_group")
            val cGeo = idx("geo_ix")
            val cLocal = when (style) {
                NameStyle.DEVICE_LANGUAGE -> localeColumn(col, locale)
                else -> null
            }
            val out = ArrayList<Species>(rows.size)
            for (r in rows.drop(1)) {
                if (r.size <= cGeo) continue
                val sci = r[cSci]
                val group = when (r[cGroup]) {
                    "Aves" -> SoundGroup.BIRD
                    "Amphibia" -> SoundGroup.AMPHIBIAN
                    "Insecta" -> SoundGroup.INSECT
                    "Mammalia" -> if (sci == "Homo sapiens") SoundGroup.HUMAN else SoundGroup.MAMMAL
                    else -> SoundGroup.NOISE
                }
                val local = when (style) {
                    NameStyle.SCIENTIFIC -> if (group == SoundGroup.NOISE) null else sci
                    else -> cLocal?.let { r.getOrNull(it) }?.takeIf { it.isNotBlank() }
                }
                out += Species(
                    ix = r[cIx].toInt(),
                    birdnetId = r[cId],
                    scientific = sci,
                    commonEn = r[cCommon],
                    localName = local,
                    group = group,
                    geoIx = r[cGeo].toIntOrNull() ?: -1,
                    iucn = if (group.isAnimal) status[sci] ?: Iucn.NE else Iucn.NE,
                )
            }
            out.sortBy { it.ix }
            require(out.withIndex().all { it.index == it.value.ix }) { "labels.csv ix column is not contiguous" }
            return SpeciesCatalog(out)
        }

        private fun localeColumn(cols: Map<String, Int>, locale: Locale): Int? {
            val lang = locale.language
            val country = locale.country
            val candidates = listOf(
                "common_name_${lang}_$country",
                "common_name_$lang-$country",
                "common_name_$lang",
            )
            if (lang == "en") return cols["common_name_en"]
            return candidates.firstNotNullOfOrNull { cols[it] }
        }
    }
}
