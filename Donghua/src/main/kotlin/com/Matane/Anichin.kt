package com.Matane

import org.jsoup.nodes.Element
import com.lagradost.api.Log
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

    private val imageRequestHeaders: Map<String, String>
        get() = mapOf(
            "Referer" to "$mainUrl/",
            "Accept-Language" to "id-ID,id;q=0.9,en-US;q=0.8,en;q=0.7"
        )

    override val mainPage = mainPageOf(
        "anime/?order=update" to "Rilisan Terbaru",
        "anime/?status=&type=&order=popular" to "Paling Populer",
        "anime/?status=ongoing&order=update" to "Series Ongoing",
        "anime/?status=completed&order=update" to "Series Completed",
        "anime/?status=hiatus&order=update" to "Series Drop/Hiatus",
        "anime/?type=movie&order=update" to "Movie"
    )

    // Avoid placeholders and prefer the actual image inside the poster card.
    // WordPress lazy-load plugins can store images in data-src or srcset.
    private fun Element.posterUrl(): String? {
        val imageNodes = if (tagName().equals("img", ignoreCase = true)) {
            listOf(this)
        } else {
            select("img, picture source").toList()
        }
        val keys = listOf(
            "data-src", "data-lazy-src", "data-original", "data-original-src",
            "data-cfsrc", "data-thumb", "data-lazy", "data-echo",
            "data-srcset", "data-lazy-srcset", "srcset", "src"
        )

        fun normalize(raw: String): String? {
            val value = raw.trim().trim('\'', '"')
                .replace("&amp;", "&")
            if (value.isBlank() ||
                value.startsWith("data:", ignoreCase = true) ||
                value.startsWith("blob:", ignoreCase = true) ||
                value.startsWith("javascript:", ignoreCase = true) ||
                listOf("placeholder", "no-image", "noimage", "loading", "blank.gif")
                    .any { value.contains(it, ignoreCase = true) }
            ) return null

            // Jsoup resolves against the document's real base URI, including CDN paths.
            val absolute = when {
                value.startsWith("//") -> "https:$value"
                value.startsWith("http://", true) || value.startsWith("https://", true) -> value
                else -> {
                    val base = ownerDocument()?.baseUri().orEmpty().ifBlank { "$mainUrl/" }
                    try {
                        java.net.URI(base).resolve(value).toString()
                    } catch (_: Exception) {
                        return null
                    }
                }
            }
            return absolute.takeIf {
                it.startsWith("https://", true) || it.startsWith("http://", true)
            }
        }

        fun srcsetCandidates(value: String): List<String> =
            value.split(",").map { it.trim().substringBefore(" ").trim() }.filter { it.isNotBlank() }

        // Prefer an actual image, not an unrelated CSS background in the card.
        for (node in imageNodes) {
            for (key in keys) {
                val raw = node.attr(key).trim()
                if (raw.isBlank()) continue
                val candidates = if (key.contains("srcset")) srcsetCandidates(raw) else listOf(raw)
                for (candidate in candidates) normalize(candidate)?.let { return it }
            }
        }

        val backgroundPattern = Regex("""url\(\s*['"]?([^)'"]+)""", RegexOption.IGNORE_CASE)
        for (node in listOf(this) + select("[style]")) {
            val background = backgroundPattern.find(node.attr("style"))?.groupValues?.getOrNull(1)
            background?.let { normalize(it)?.let { url -> return url } }
        }
        return null
    }

    private fun Element.metaPosterUrl(): String? {
        val meta = selectFirst(
            "meta[property=og:image:secure_url], meta[property=og:image], meta[name=twitter:image]"
        ) ?: return null
        val candidate = meta.attr("content").trim()
        if (candidate.isBlank() || candidate.startsWith("data:", ignoreCase = true)) return null
        return try {
            val uri = java.net.URI(candidate)
            if (uri.isAbsolute) candidate else java.net.URI("$mainUrl/").resolve(uri).toString()
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val document = app.get("$mainUrl/${request.data}&page=$page", headers = imageRequestHeaders).document
        val home = document.select("article.bs, div.listupd > article").mapNotNull { it.toSearchResult() }
        Log.d("DonghuaPoster", "$name home page=$page results=${home.size} withPoster=${home.count { !it.posterUrl.isNullOrBlank() }}")

        return newHomePageResponse(
            list = HomePageList(
                name = request.name,
                list = home,
                isHorizontalImages = false
            ),
            hasNext = true
        )
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val anchor = selectFirst("a[href]") ?: return null
        val href = fixUrlNull(anchor.attr("href")) ?: return null
        val title = selectFirst("div.tt")?.ownText()?.trim().orEmpty()
            .ifBlank { anchor.attr("title").trim() }
            .ifBlank { anchor.text().trim() }
        if (title.isBlank()) return null
        val poster = selectFirst("div.bsx")?.posterUrl() ?: posterUrl()
        Log.d("DonghuaPoster", "$name search: $title | poster=${poster?.substringBefore('?') ?: "NULL"}")
        val type = if (selectFirst("div.typez")?.text().orEmpty()
                .contains("Movie", ignoreCase = true)) TvType.Movie else TvType.Anime

        return newAnimeSearchResponse(title, href, type) {
            posterUrl = poster
            posterHeaders = imageRequestHeaders
        }
    }

    override suspend fun search(query: String, page: Int): SearchResponseList {
        val document = app.get("$mainUrl/page/$page/?s=$query", headers = imageRequestHeaders).documentLarge
        return document.select("article.bs, div.listupd > article")
            .mapNotNull { it.toSearchResult() }
            .toNewSearchResponseList()
    }

    override suspend fun load(url: String): LoadResponse {
        val document = app.get(url, headers = imageRequestHeaders).documentLarge
        val title = document.selectFirst("h1.entry-title")?.text()?.trim().orEmpty()
        val href = document.selectFirst("div.eplister > ul > li a")?.attr("href").orEmpty()
        val poster = document.metaPosterUrl()
            ?: document.selectFirst("div.thumb img")?.posterUrl()
            ?: document.selectFirst("div.thumb")?.posterUrl()
            ?: document.selectFirst(".thumb")?.posterUrl()
        Log.d("DonghuaPoster", "$name detail: $title | poster=${poster?.substringBefore('?') ?: "NULL"}")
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
                posterHeaders = imageRequestHeaders
                plot = description
            }
        } else {
            newMovieLoadResponse(title, url, TvType.Movie, href) {
                posterUrl = poster
                posterHeaders = imageRequestHeaders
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
