version = 1

// Keep provider sources directly in src/main, matching the repository's Sakunime module.
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    source("src/main")
}

cloudstream {
    description = "AnimePlay Indonesia catalog and episode provider with adult categories excluded"
    language = "id"
    authors = listOf("wdysln9-ux")
    status = 1
    tvTypes = listOf("Anime", "AnimeMovie", "OVA")
    iconUrl = "https://www.google.com/s2/favicons?domain=anime-play.id&sz=%size%"
}
