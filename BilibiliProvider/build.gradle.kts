version = 3

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    source("src/main")
}

cloudstream {
    description = "BiliBili TV official anime catalog and public episode pages"
    language = "id"
    authors = listOf("wdysln9-ux")
    status = 1
    tvTypes = listOf("Anime", "AnimeMovie", "OVA")
    iconUrl = "https://www.google.com/s2/favicons?domain=bilibili.tv&sz=%size%"
}
