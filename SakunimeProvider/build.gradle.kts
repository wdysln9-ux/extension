version = 10

// Sakunime Kotlin sources are intentionally placed directly in src/main.
kotlin.sourceSets.getByName("main").kotlin.srcDir("src/main")

cloudstream {
    description = "Sakunime provider rebuilt from verified current page structure"
    language = "id"
    authors = listOf("wdysln9-ux")
    status = 1
    tvTypes = listOf("Anime", "AnimeMovie", "OVA")
    iconUrl = "https://www.google.com/s2/favicons?domain=sakunime.com&sz=%size%"
}
