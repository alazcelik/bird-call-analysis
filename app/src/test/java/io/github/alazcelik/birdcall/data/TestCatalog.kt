package io.github.alazcelik.birdcall.data

import java.util.Locale

/** A tiny hand-written labels.csv with the real column layout of the BirdNET+ V3.0 labels file. */
object TestCatalog {
    const val CHAFFINCH = 0
    const val BALD_IBIS = 1
    const val TOAD = 2
    const val HUMAN = 3
    const val GUN = 4
    const val MUSIC = 5
    const val GREAT_TIT = 6

    val LABELS = """
        ix,birdnet_id,scientific_name,common_name,taxon_group,inat_id,ebird_code,record_type,geo_ix,common_name_en,common_name_tr
        0,BN00001,Fringilla coelebs,Common Chaffinch,Aves,10069,comcha,species,0,Common Chaffinch,İspinoz
        1,BN00002,Geronticus eremita,Northern Bald Ibis,Aves,4775,nobibi,species,1,Northern Bald Ibis,Kelaynak
        2,BN00003,Bufo bufo,Common Toad,Amphibia,64968,,species,2,Common Toad,Siğil Kurbağası
        3,BN00004,Homo sapiens,Human,Mammalia,43584,,species,,Human,İnsan
        4,BN00005,Gun,Gun,Anthropogenic,,,sound_class,,Gun,Silah
        5,BN00006,Music,Music,Anthropogenic,,,sound_class,,Music,Müzik
        6,BN00007,Parus major,Great Tit,Aves,203153,gretit1,species,3,"Great Tit, Eurasian",
    """.trimIndent() + "\n"

    val IUCN = """
        scientific_name,iucn
        Fringilla coelebs,LC
        Geronticus eremita,EN
        Bufo bufo,lc
        Homo sapiens,CR
        Gun,CR
    """.trimIndent() + "\n"

    fun load(
        locale: Locale = Locale.ENGLISH,
        style: NameStyle = NameStyle.DEVICE_LANGUAGE,
        withIucn: Boolean = true,
    ): SpeciesCatalog = SpeciesCatalog.load(
        LABELS.byteInputStream(Charsets.UTF_8),
        if (withIucn) IUCN.byteInputStream(Charsets.UTF_8) else null,
        locale,
        style,
    )
}
