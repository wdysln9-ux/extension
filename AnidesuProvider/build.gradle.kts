version = 1

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    source("src/main")
}

cloudstream {
    description = "Anidesu provider with external Google login launcher"
    language = "id"
    authors = listOf("wdysln9-ux")
    status = 1
    tvTypes = listOf("Anime", "AnimeMovie", "OVA")
    iconUrl = "https://www.google.com/s2/favicons?domain=anidesu.id&sz=%size%"
}
