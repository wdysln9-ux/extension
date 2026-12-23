package com.wdysln9ux.anidesu

import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.TvType

class AnidesuProvider : MainAPI() {
    override var mainUrl = "https://play.anidesu.id"
    override var name = "Anidesu"
    override var lang = "id"
    override val hasMainPage = false
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie, TvType.OVA)
}
