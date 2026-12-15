package eu.kanade.tachiyomi.animeextension.en.aniflix

import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.AnimeSourceFactory

class AniflixFactory : AnimeSourceFactory {
    override fun createSources(): List<AnimeSource> = listOf(Aniflix())
}
