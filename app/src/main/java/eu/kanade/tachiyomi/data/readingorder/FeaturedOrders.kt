package eu.kanade.tachiyomi.data.readingorder

import android.content.Context
import androidx.annotation.StringRes
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.comics.ComicTitles
import eu.kanade.tachiyomi.data.comics.TextCache
import eu.kanade.tachiyomi.data.comics.requestText
import eu.kanade.tachiyomi.data.comics.tokenClient
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.util.system.withIOContext
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import timber.log.Timber
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** A well-known list and its cover, when there is one */
data class FeaturedOrder(
    val item: CatalogueItem,
    val cover: String?,
    /** The film or series it goes with */
    val release: Release? = null,
    /** On BatCave, for its cover when there is no other */
    val comic: OrderComic? = null,
    /** How its title starts, when it has to be looked up */
    val missing: String? = null,
)

/** A film or series that is made after comics */
data class Release(
    val name: String,
    val date: LocalDate,
    /** The day isn't known yet */
    val isYearOnly: Boolean = false,
) {
    override fun toString(): String {
        val format = DateTimeFormatter.ofPattern(if (isYearOnly) "yyyy" else "MMM yyyy")
        return "${date.format(format)} · $name"
    }
}

/**
 * @param page the page on Wikipedia that has a cover for it
 * @param comic how the title of a comic on BatCave starts that has one, when Wikipedia doesn't
 */
class FeaturedPick(
    val path: String,
    val page: String?,
    val release: Release? = null,
    val comic: String? = null,
)

data class FeaturedSection(
    @param:StringRes val name: Int,
    val orders: List<FeaturedOrder>,
)

/**
 * Well-known lists for who doesn't know what to look for. They are chosen by hand, as nothing tells how
 * popular a list is. The covers come with one request to Wikipedia. BatCave is only asked for the few it doesn't have.
 */
class FeaturedOrders(
    private val context: Context,
) {
    private val catalogue = OrderCatalogue(context)
    private val client by lazy { Injekt.get<NetworkHelper>().tokenClient() }

    private val library = OrderLibrary(context)
    private val cache = TextCache(File(context.cacheDir, "reading_order_about"))

    suspend fun getSections(): List<FeaturedSection> =
        withIOContext {
            // A list that is gone from the collection is left out
            val items = catalogue.getItems().associateBy { it.path }
            val covers =
                try {
                    getCovers()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.w(e)
                    emptyMap()
                }
            rowsOn(LocalDate.now())
                .map { (name, picks) ->
                    val orders =
                        picks.mapNotNull { pick ->
                            items["${pick.path}.cbl"]?.let { FeaturedOrder(it, covers[pick.page], pick.release, missing = pick.comic) }
                        }
                    FeaturedSection(name, orders)
                }.filter { it.orders.isNotEmpty() }
        }

    /** Looks up the covers that Wikipedia doesn't have, one after the other, and gives [sections] with each that is found. */
    suspend fun addMissing(
        sections: List<FeaturedSection>,
        onFound: (List<FeaturedSection>) -> Unit,
    ) {
        // These can wait for that
        if (OrderLookupJob.isCheckNeeded(context)) return
        var current = sections
        sections.flatMap { it.orders }.mapNotNull { it.missing }.distinct().forEach { title ->
            val comic = findComic(title) ?: return@forEach
            current =
                current.map { section ->
                    section.copy(orders = section.orders.map { if (it.missing == title) it.copy(comic = comic) else it })
                }
            onFound(current)
        }
    }

    private suspend fun findComic(title: String): OrderComic? =
        withIOContext {
            val text =
                cache.get("batcave:$title", TextCache.MONTH_MS) {
                    val (found, _) = library.search(ComicTitles.query(title.substringBefore(" (")))
                    val comic = found.firstOrNull { it.title.startsWith(title, ignoreCase = true) }
                    json.encodeToString(comic?.let { OrderComic(it.url, it.title, it.thumbnail_url) })
                }
            json.decodeFromString<OrderComic?>(text)
        }

    /** By the name of the page */
    private suspend fun getCovers(): Map<String, String> {
        val pages = (SCREEN + CHOSEN.flatMap { it.second }).mapNotNull { it.page }.distinct()
        val url =
            "https://en.wikipedia.org/w/api.php"
                .toHttpUrl()
                .newBuilder()
                .addQueryParameter("action", "query")
                .addQueryParameter("format", "json")
                .addQueryParameter("formatversion", "2")
                .addQueryParameter("titles", pages.joinToString("|"))
                .addQueryParameter("prop", "pageimages")
                .addQueryParameter("piprop", "thumbnail")
                .addQueryParameter("pithumbsize", "400")
                .addQueryParameter("pilimit", "50")
                .addQueryParameter("pilicense", "any")
                .build()
                .toString()
        val text = cache.get(url, TextCache.MONTH_MS) { client.requestText("Wikipedia", GET(url, headers)) }
        return json
            .decodeFromString<Answer>(text)
            .query.pages
            .mapNotNull { page -> page.thumbnail?.let { page.title to it.source } }
            .toMap()
    }

    @Serializable
    private class Answer(
        val query: Query,
    )

    @Serializable
    private class Query(
        val pages: List<Page>,
    )

    @Serializable
    private class Page(
        val title: String,
        val thumbnail: Image? = null,
    )

    @Serializable
    private class Image(
        val source: String,
    )

    companion object {
        const val USER_AGENT = "Grayghost"
        private val headers = Headers.headersOf("User-Agent", USER_AGENT)
        private val json = Json { ignoreUnknownKeys = true }

        private const val MARVEL = "Marvel/Events/CBRO"
        private const val DC = "DC/Events/CBRO"
        private const val DC_GEEKS = "DC/Events/LoCG"
        private const val MARVEL_GEEKS = "Marvel/Events/LoCG"

        /** A film or series is new for this long */
        private const val NEW_MONTHS = 8L

        private val DOOMSDAY = Release("Avengers: Doomsday", LocalDate.of(2026, 12, 18))
        private val MAN_OF_TOMORROW = Release("Man of Tomorrow", LocalDate.of(2027, 7, 9))
        private val SECRET_WARS = Release("Avengers: Secret Wars", LocalDate.of(2027, 12, 17))

        /** What to read with films and series, by what was announced in December 2026 */
        private val SCREEN =
            listOf(
                FeaturedPick("$MARVEL_GEEKS/[2025-Present] One World Under Doom (Marvel Comics)(LoCG)", "One World Under Doom", DOOMSDAY),
                FeaturedPick("Marvel/Creator Runs/[Marvel] [2009-2012] Fantastic Four by Jonathan Hickman", "Future Foundation", DOOMSDAY),
                FeaturedPick(
                    "DC/Creator Runs/[DC] [2004-2013] Green Lantern by Geoff Johns",
                    "Green Lantern: Rebirth",
                    Release("Lanterns", LocalDate.of(2026, 8, 16)),
                ),
                FeaturedPick(
                    "Marvel/Characters/Spider-Man/Spider-Man Complete 616  Chronology (reddit)/[Spider-Man] 37 - Brand New Day - Part 1",
                    "Brand New Day (comics)",
                    Release("Spider-Man: Brand New Day", LocalDate.of(2026, 7, 31)),
                ),
                FeaturedPick(
                    "DC/Creator Runs/[DC] [2021-2022] Supergirl_ Woman of Tomorrow by Tom King",
                    "Supergirl (comic book)",
                    Release("Supergirl", LocalDate.of(2026, 6, 26)),
                ),
                FeaturedPick(
                    "Marvel/Creator Runs/[Marvel] [1962-1966] Spider-Man by Stan Lee & Steve Ditko",
                    "The Amazing Spider-Man",
                    Release("Your Friendly Neighborhood Spider-Man season 2", LocalDate.of(2027, 1, 13)),
                ),
                FeaturedPick(
                    "Image/Master Reading Order/Invincible Universe/[Image] Invincible Universe (WEB-KCV)",
                    "Invincible (comics)",
                    Release("Invincible season 5", LocalDate.of(2027, 2, 17)),
                ),
                FeaturedPick(
                    "Marvel/Creator Runs/[Marvel] [1979-1993] Daredevil by Frank Miller",
                    "Born Again (comics)",
                    Release("Daredevil: Born Again season 3", LocalDate.of(2027, 3, 31), isYearOnly = true),
                ),
                FeaturedPick(
                    "$MARVEL/2012-2016 - Marvel NOW!/[Marvel] Spider-Verse (WEB-CBRO)",
                    "Spider-Verse",
                    Release("Beyond the Spider-Verse", LocalDate.of(2027, 6, 18)),
                ),
                FeaturedPick(
                    "$DC/2023-2024 - Dawn of DC/[DC Comics] Superman House of Brainiac (WEB-CBRO)",
                    null,
                    MAN_OF_TOMORROW,
                    comic = "Superman: House of Brainiac Special (2024",
                ),
                FeaturedPick(
                    "Marvel/Events/CBH/[Marvel] [2015-2016] Secret Wars (Simplified) (CBH)",
                    "Secret Wars (2015 comic book)",
                    SECRET_WARS,
                ),
                FeaturedPick("$MARVEL/1982-1985 - Part 3/[Marvel] Marvel Super Heroes Secret Wars (WEB-CBRO)", "Secret Wars", SECRET_WARS),
                FeaturedPick(
                    "DC/Creator Runs/[DC] [1993-2005] Batman by Loeb and Sale",
                    "Batman: The Long Halloween",
                    Release("The Batman Part II", LocalDate.of(2028, 2, 18)),
                ),
                FeaturedPick(
                    "DC/Creator Runs/[DC] [2017-2019] Mister Miracle by Tom King",
                    null,
                    Release("Mister Miracle", LocalDate.of(2028, 12, 31), isYearOnly = true),
                    comic = "Mister Miracle (2017",
                ),
            )

        private val CHOSEN: List<Pair<Int, List<FeaturedPick>>> =
            listOf(
                R.string.order_featured_popular to
                    listOf(
                        FeaturedPick("DC/Events/CBH/[DC Comics] [2024-2026] Absolute Universe (CBH)", "Absolute Universe"),
                        FeaturedPick(
                            "Image/Master Reading Order/Energon Universe/[Image] [2023-Present] Energon Universe (CBH)",
                            "Void Rivals",
                        ),
                        FeaturedPick(
                            "Marvel/Events/CBH/[Marvel] [2024-2026] The New Marvel Ultimate Universe 2.0 (CBH)",
                            "Ultimate Universe",
                        ),
                        FeaturedPick(
                            "Image/Master Reading Order/Massive-Verse (Radiant Black)/[Image] [2014-2026] Massive-Verse (LoCG)",
                            "Radiant Black",
                        ),
                        FeaturedPick(
                            "$MARVEL_GEEKS/[2025-2026] X-Men Age of Revelation (Marvel Comics)(LoCG)",
                            null,
                            comic = "X-Men: Age of Revelation Overture (2025",
                        ),
                        FeaturedPick(
                            "$MARVEL_GEEKS/[2025-2026] Amazing Spider-Man - Venom Death Spiral (Marvel Comics)(LoCG)",
                            null,
                            comic = "Amazing Spider-Man / Venom: Death Spiral (2026",
                        ),
                    ),
                R.string.order_featured_marvel to
                    listOf(
                        FeaturedPick("$MARVEL_GEEKS/[2006-2007] Civil War (Marvel Comics)(LoCG)", "Civil War (comics)"),
                        FeaturedPick("$MARVEL/1986-1993 - Part 4/[Marvel] Infinity Gauntlet (WEB-CBRO)", "The Infinity Gauntlet"),
                        FeaturedPick("$MARVEL_GEEKS/[2005-2006] House of M (Marvel Comics)(LoCG)", "House of M"),
                        FeaturedPick("$MARVEL/2005-2009 - Part 8/[Marvel] Annihilation (WEB-CBRO)", "Annihilation (comics)"),
                        FeaturedPick("$MARVEL_GEEKS/[2007-2008] World War Hulk (Marvel Comics)(LoCG)", "World War Hulk"),
                        FeaturedPick("$MARVEL_GEEKS/[2007-2009] Secret Invasion (Marvel Comics)(LoCG)", "Secret Invasion"),
                        FeaturedPick("$MARVEL/2011-2012 - Part 10/[Marvel] Avengers vs. X-Men (WEB-CBRO)", "Avengers vs. X-Men"),
                        FeaturedPick("$MARVEL/2012-2016 - Marvel NOW!/[Marvel] Infinity (WEB-CBRO)", "Infinity (comic book)"),
                        FeaturedPick("$MARVEL/2012-2016 - Marvel NOW!/[Marvel] Spider-Verse (WEB-CBRO)", "Spider-Verse"),
                        FeaturedPick("$MARVEL/2019-2021 - Part 11/[Marvel] King In Black (WEB-CBRO)", "King in Black"),
                    ),
                R.string.order_featured_dc to
                    listOf(
                        FeaturedPick("$DC_GEEKS/[1984-1986] Crisis on Infinite Earths (DC Comics)(LoCG)", "Crisis on Infinite Earths"),
                        FeaturedPick("$DC/1991-1997 - Part 3/[DC Comics] Knightfall Saga (WEB-CBRO)", "Batman: Knightfall"),
                        FeaturedPick("$DC/1997-2002 - Part 4/[DC Comics] Batman- No Man's Land (WEB-CBRO)", "Batman: No Man's Land"),
                        FeaturedPick("$DC/2005-2009 - Part 6/[DC Comics] Infinite Crisis (WEB-CBRO)", "Infinite Crisis"),
                        FeaturedPick("$DC/2005-2009 - Part 6/[DC Comics] Sinestro Corps War (WEB-CBRO)", "Sinestro Corps War"),
                        FeaturedPick("$DC/2008-2011 - Part 7/[DC Comics] Blackest Night (WEB-CBRO)", "Blackest Night"),
                        FeaturedPick("$DC/2008-2011 - Part 7/[DC Comics] Final Crisis (WEB-CBRO)", "Final Crisis"),
                        FeaturedPick("$DC/2008-2011 - Part 7/[DC Comics] Flashpoint (WEB-CBRO)", "Flashpoint (comics)"),
                        FeaturedPick("$DC_GEEKS/[2017-2018] Dark Nights Metal (DC Comics)(LoCG)", "Dark Nights: Metal"),
                        FeaturedPick("$DC/2010-2021 - Part 8/[DC Comics] DCeased (WEB-CBRO)", "DCeased"),
                    ),
                R.string.order_featured_start to
                    listOf(
                        FeaturedPick("DC/Creator Runs/[DC] [2006-2008] All-Star Superman by Grant Morrison", "All-Star Superman"),
                        FeaturedPick("Marvel/Creator Runs/[Marvel] [2004-2008] Astonishing X-Men by Joss Whedon", "Astonishing X-Men"),
                        FeaturedPick("DC/Creator Runs/[DC] [1998-2009] Planetary by Ellis & Cassaday", "Planetary (comics)"),
                        FeaturedPick("Dynamite/Characters/The Boys/[Dynamite] The Boys (WEB-CBRO)", "The Boys (comics)"),
                        FeaturedPick(
                            "Image/Master Reading Order/Invincible Universe/[Image] Invincible Universe (WEB-KCV)",
                            "Invincible (comics)",
                        ),
                    ),
            )

        /** The rows on [today]. What came out goes from one row to the next by itself, and a list is only in the first it fits. */
        fun rowsOn(today: LocalDate): List<Pair<Int, List<FeaturedPick>>> {
            val (out, coming) = SCREEN.partition { it.release!!.date <= today }
            val recent = out.filter { it.release!!.date > today.minusMonths(NEW_MONTHS) }.sortedByDescending { it.release!!.date }
            val screen =
                listOf(
                    R.string.order_featured_screen to recent,
                    R.string.order_featured_coming to coming.sortedBy { it.release!!.date },
                )
            val seen = HashSet<String>()
            return (CHOSEN.take(1) + screen + CHOSEN.drop(1)).map { (name, picks) -> name to picks.filter { seen.add(it.path) } }
        }
    }
}
