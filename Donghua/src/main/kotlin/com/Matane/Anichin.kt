package com.Matane

import org.jsoup.nodes.Element
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.Jsoup

open class Anichin : MainAPI() {
    override var mainUrl = "https://anichin.moe"
    override var name = "Donghua Anichin"
    override val hasMainPage = true
    override var lang = "id"
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Movie, TvType.Anime)

    override val mainPage = mainPageOf(
        "anime/?order=update" to "Rilisan Terbaru",
        "anime/?status=&type=&order=popular" to "Paling Populer",
        "anime/?status=ongoing&order=update" to "Series Ongoing",
        "anime/?status=completed&order=update" to "Series Completed",
        "anime/?status=hiatus&order=update" to "Series Drop/Hiatus",
        "anime/?type=movie&order=update" to "Movie"
    )

    // Pilih URL gambar asli lebih dahulu, jangan mengambil placeholder dari src.
    private fun Element.posterUrl(): String? {
        val nodes = listOf(this) + select("img, source, picture, [style]")
        val preferredKeys = listOf(
            "data-src", "data-lazy-src", "data-original", "data-original-src",
            "data-cfsrc", "data-thumb", "data-lazy", "data-echo",
            "data-srcset", "data-lazy-srcset", "srcset", "src"
        )

        fun validImageUrl(value: String): Boolean {
            val candidate = value.trim().trim('\'', '"')
            return candidate.isNotBlank() &&
                !candidate.startsWith("data:", ignoreCase = true) &&
                !candidate.startsWith("blob:", ignoreCase = true) &&
                !candidate.contains("placeholder", ignoreCase = true) &&
                !candidate.contains("no-image", ignoreCase = true) &&
                !candidate.contains("noimage", ignoreCase = true) &&
                !candidate.contains("loading", ignoreCase = true) &&
                !candidate.contains("blank.gif", ignoreCase = true)
        }

        for (key in preferredKeys) {
            for (node in nodes) {
                val value = node.attr(key).trim()
                if (value.isBlank()) continue

                val candidate = if (key.contains("srcset")) {
                    value.split(",").firstOrNull()?.trim()?.substringBefore(" ")?.trim().orEmpty()
                } else {
                    value
                }

                if (validImageUrl(candidate)) return fixUrlNull(candidate)
            }
        }

        // Fallback untuk tema yang menyimpan poster sebagai background-image.
        val backgroundPattern = Regex("""url\(\s*['"]?([^)'"]+)""", RegexOption.IGNORE_CASE)
        for (node in nodes) {
            val style = node.attr("style")
            val candidate = backgroundPattern.find(style)?.groupValues?.getOrNull(1)?.trim()
            if (candidate != null && validImageUrl(candidate)) return fixUrlNull(candidate)
        }

        return null
    }

    private fun Element.metaPosterUrl(): String? {
        val raw = select(
            "meta[property=og:image], meta[property=og:image:secure_url], meta[name=twitter:image]"
        ).map { it.attr("content").trim() }
            .firstOrNull { it.isNotBlank() && !it.startsWith("data:", ignoreCase = true) }
            ?: return null

        return fixUrlNull(raw)
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val document = app.get("$mainUrl/${request.data}&page=$page").documentLarge
        val home = document.select("div.listupd > article").mapNotNull { it.toSearchResult() }

        return newHomePageResponse(
            list = HomePageList(
                name = request.name,
                list = home,
                isHorizontalImages = false
            ),
            hasNext = true
        )
    }

    private fun Element.toSearchResult(): SearchResponse {
        val anchor = selectFirst("div.bsx > a") ?: selectFirst("a") ?: this
        val title = anchor.attr("title").ifBlank {
            selectFirst(".tt, .title")?.text()?.trim().orEmpty()
        }
        val href = fixUrl(anchor.attr("href"))
        val poster = selectFirst("div.bsx")?.posterUrl() ?: posterUrl()

        return newMovieSearchResponse(title, href, TvType.Movie) {
            posterUrl = poster
            posterHeaders = mapOf("Referer" to "$mainUrl/")
        }
    }

    override suspend fun search(query: String, page: Int): SearchResponseList {
        val document = app.get("$mainUrl/page/$page/?s=$query").documentLarge
        return document.select("div.listupd > article")
            .mapNotNull { it.toSearchResult() }
            .toNewSearchResponseList()
    }

    override suspend fun load(url: String): LoadResponse {
        val document = app.get(url).documentLarge
        val title = document.selectFirst("h1.entry-title")?.text()?.trim().orEmpty()
        val href = document.selectFirst("div.eplister > ul > li a")?.attr("href").orEmpty()
        val poster = document.selectFirst("div.thumb")?.posterUrl()
            ?: document.selectFirst(".thumb")?.posterUrl()
            ?: document.metaPosterUrl()
        val description = document.selectFirst("div.entry-content")?.text()?.trim()
        val type = document.selectFirst(".spe")?.text().orEmpty()
        val tvtag = if (type.contains("Movie", ignoreCase = true)) TvType.Movie else TvType.TvSeries

        return if (tvtag == TvType.TvSeries) {
            val episodes = document.select("div.eplister > ul > li").mapNotNull { info ->
                val episodeUrl = info.selectFirst("a")?.attr("href").orEmpty()
                if (episodeUrl.isBlank()) return@mapNotNull null

                val episodePoster = info.posterUrl()
                val epnum = info.selectFirst("div.epl-num")?.text()?.toIntOrNull()

                newEpisode(episodeUrl) {
                    episode = epnum
                    name = epnum?.let { "Episode $it" } ?: "Episode"
                    posterUrl = episodePoster
                }
            }

            newTvSeriesLoadResponse(title, url, TvType.Anime, episodes.reversed()) {
                posterUrl = poster
                posterHeaders = mapOf("Referer" to "$mainUrl/")
                plot = description
            }
        } else {
            newMovieLoadResponse(title, url, TvType.Movie, href) {
                posterUrl = poster
                posterHeaders = mapOf("Referer" to "$mainUrl/")
                plot = description
            }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val document = app.get(data).document
        document.select("div.mobius > select.mirror > option")
            .mapNotNull {
                fixUrl(Jsoup.parse(base64Decode(it.attr("value"))).select("iframe").attr("src"))
            }
            .amap {
                if (it.startsWith(mainUrl)) {
                    app.get(it, referer = "$mainUrl/").document.select("iframe").attr("src")
                } else {
                    it
                }
            }
            .amap { loadExtractor(httpsify(it), data, subtitleCallback, callback) }

        return true
    }
}
