version = 15

// Include Kotlin files stored directly in src/main.
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    source("src/main")
}

cloudstream {
    description = "Sakunime provider using the live SankaAnime API for listings, details and streams"
    language = "id"
    authors = listOf("wdysln9-ux")
    status = 1
    tvTypes = listOf("Anime", "AnimeMovie", "OVA")
    iconUrl = "https://www.google.com/s2/favicons?domain=sakunime.com&sz=%size%"
}
