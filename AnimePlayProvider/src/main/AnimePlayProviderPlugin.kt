package com.wdysln9ux.animeplay

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class AnimePlayProviderPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(AnimePlayProvider())
    }
}
