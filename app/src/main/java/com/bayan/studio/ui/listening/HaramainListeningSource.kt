package com.bayan.studio.ui.listening

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import com.bayan.studio.data.PublicAssetCache
import com.bayan.studio.data.QuranRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.io.IOException
import java.text.Normalizer

internal const val HaramainHome = "https://tilawatalharamain.com"

internal enum class HaramainMosque(val key: String, val label: String, initials: String) {
    MAKKAH("makkah", "الحرم المكي", "مكة"),
    MADINAH("madinah", "الحرم المدني", "ط");

    val provider = ListeningProvider("tilawatalharamain.com.$key", "تلاوات الحرمين · $label",
        HaramainHome, initials, "$HaramainHome/img/mosques/mosque-$key.png", ListeningSourceStatus.SELECTED_RECORDINGS)
}

internal fun haramainListeningSources(context: Context, cache: PublicAssetCache): List<ListeningSource> {
    val quran = QuranRepository(context)
    return HaramainMosque.entries.map { mosque ->
        val pages = HaramainWebPages(mosque, cache)
        HaramainListeningSource(mosque, pages::read) {
            quran.initializeChapters()
            quran.surahs.associate { haramainChapterKey(it.name) to it.id.toString() }
        }
    }
}

/** The publisher scopes its directories by mosque. Category and recording numbers are distinct namespaces. */
internal class HaramainListeningSource(
    private val mosque: HaramainMosque,
    private val read: suspend (String) -> HaramainPage,
    private val chapterNames: suspend () -> Map<String, String>,
) : ListeningSource {
    override val id = mosque.provider.id
    override val name = mosque.provider.name

    override suspend fun catalog(): ListeningCatalog = coroutineScope {
        suspend fun section(name: String) = try {
            directory(name)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        val mushafs = async { section("quran") }
        val prayers = section("prayers")
        val collections = mushafs.await()
        if (prayers == null && collections == null) throw IOException("تعذّر تحميل فهرس ${mosque.label}.")
        val readers = collections.orEmpty().filter { it.count != 0 }.map { category ->
            val reader = categoryReaderName(category.title)
            ListeningReader(id, name, "quran-${category.id}", reader, category.title, "$reader ${category.title} ${mosque.label}",
                needsEditions = true)
        }.toMutableList()
        if (prayers.orEmpty().any { it.count != 0 }) {
            readers.add(0, ListeningReader(id, name, "prayers", "تلاوات الفروض", mosque.label,
                "تلاوات الفروض الصلاة الصلوات ${mosque.label}", chapterIds = emptySet(), needsEditions = true,
                personKey = "$id:prayers", isArchive = true))
        }
        ListeningCatalog(emptyList(), readers)
    }

    override suspend fun editions(reader: ListeningReader): List<ListeningReader> {
        require(reader.sourceId == id)
        if (!reader.needsEditions) return listOf(reader)
        if (reader.id == "prayers") {
            return directory("prayers").filter { it.count != 0 }.map { year ->
                reader.copy(id = "prayers|${year.id}", detail = year.title, needsEditions = false)
            }
        }
        val root = quranRoot(reader.id)
        return editionLeaves(reader, root, listOf(root.id))
    }

    private suspend fun editionLeaves(reader: ListeningReader, node: HaramainCategory, path: List<String>): List<ListeningReader> {
        val page = listing("quran", node.id)
        val direct = if (page.recordings.isEmpty()) emptyList() else {
            val ids = haramainChapters(page.recordings, chapterNames()).keys
            if (ids.isEmpty()) emptyList() else {
                val route = path.drop(1).ifEmpty { listOf(node.id) }.joinToString(".")
                listOf(reader.copy(id = "${reader.id}|$route", detail = node.title, chapterIds = ids, needsEditions = false))
            }
        }
        val children = page.categories.filter { it.count != 0 && it.id !in path }
        return direct + coroutineScope {
            children.map { child -> async { editionLeaves(reader, child, path + child.id) } }.awaitAll().flatten()
        }
    }

    override suspend fun availableChapterIds(readerId: String): Set<String> {
        if (readerId == "prayers" || readerId.startsWith("prayers|")) return emptySet()
        if (!readerId.contains('|')) {
            val reader = catalog().readers.firstOrNull { it.id == readerId } ?: return emptySet()
            return editions(reader).flatMap { it.chapterIds.orEmpty() }.toSet()
        }
        return quranRecordings(readerId).second.keys
    }

    override suspend fun archivePage(reader: ListeningReader, cursor: String?): ListeningArchivePage? {
        if (reader.sourceId != id || !reader.isArchive || !reader.id.startsWith("prayers|")) return null
        val year = prayerYear(reader.id)
        val published = listing("prayers", year.id).recordings.asReversed()
        val start = if (cursor == null) 0 else {
            val index = published.indexOfFirst { it.id == cursor }
            if (index < 0) throw StaleListeningArchiveCursor()
            index + 1
        }
        val end = (start + 30).coerceAtMost(published.size)
        val records = published.subList(start, end)
        return ListeningArchivePage(records.map { row ->
            val reciter = row.reader ?: "لم يذكر المصدر اسم القارئ"
            ListeningTrack(ListeningTrackId(id, reader.id, "prayer-${row.id}"), row.title.substringBefore('|').trim().ifEmpty { row.title },
                reciter, year.title, name, personKey = row.reader?.let(::listeningPersonKey))
        }, records.lastOrNull()?.id?.takeIf { end < published.size })
    }

    override suspend fun recording(track: ListeningTrackId): Uri = recordingUrl(track).toUri()

    internal suspend fun recordingUrl(track: ListeningTrackId): String {
        require(track.sourceId == id && track.ayahs == null)
        val section: String
        val category: String
        val recording: HaramainRow?
        if (track.readerId.startsWith("prayers|")) {
            section = "prayers"
            category = prayerYear(track.readerId).id
            val item = track.chapterId.removePrefix("prayer-")
            require(track.chapterId == "prayer-$item" && haramainId.matches(item))
            recording = listing(section, category).recordings.singleOrNull { it.id == item }
        } else {
            require(track.chapterId.chapterOrdinal() != null)
            section = "quran"
            val (leaf, entries) = quranRecordings(track.readerId)
            category = leaf.id
            recording = entries[track.chapterId]
        }
        if (recording == null) throw IOException("لم يعد هذا التسجيل معروضًا في مجموعة الحرم المحدد.")
        val detail = read("$HaramainHome/$section/${recording.id}")
        if (category !in detail.parents) throw IOException("تعذّر التحقق من مجموعة تسجيل الحرم.")
        return detail.audio ?: throw IOException("لا يوفّر الناشر ملفًا صوتيًا لهذا التسجيل.")
    }

    private suspend fun prayerYear(readerId: String): HaramainCategory {
        val year = readerId.removePrefix("prayers|")
        require(haramainId.matches(year))
        return directory("prayers").singleOrNull { it.id == year } ?: throw IOException("لا تتوفر السنة في هذا الحرم.")
    }

    private suspend fun quranRoot(readerId: String): HaramainCategory {
        val key = readerId.substringBefore('|').removePrefix("quran-")
        require(readerId.startsWith("quran-") && haramainId.matches(key))
        return directory("quran").singleOrNull { it.id == key } ?: throw IOException("لا تتوفر مجموعة المصاحف في هذا الحرم.")
    }

    private suspend fun quranRecordings(readerId: String): Pair<HaramainCategory, Map<String, HaramainRow>> {
        var node = quranRoot(readerId)
        val route = readerId.substringAfter('|', node.id).split('.')
        require(route.all(haramainId::matches))
        if (route != listOf(node.id)) {
            for (child in route) {
                node = listing("quran", node.id).categories.singleOrNull { it.id == child }
                    ?: throw IOException("لم يعد إصدار المصحف متاحًا في هذا الحرم.")
            }
        }
        return node to haramainChapters(listing("quran", node.id).recordings, chapterNames())
    }

    private suspend fun directory(section: String) = pages("$HaramainHome/$section").categories

    private suspend fun listing(section: String, category: String) = pages("$HaramainHome/$section/c/$category")

    private suspend fun pages(firstUrl: String): HaramainPage {
        var page = read(firstUrl)
        if (page.next == null) return page
        val visited = mutableSetOf(firstUrl)
        val categories = page.categories.toMutableList()
        val recordings = page.recordings.toMutableList()
        while (true) {
            val next = page.next ?: break
            if (!visited.add(next)) throw IOException("تكرّر رابط الصفحة التالية لدى الناشر.")
            page = read(next)
            categories += page.categories
            recordings += page.recordings
        }
        return HaramainPage(categories.distinctBy { it.id }, recordings.distinctBy { it.id })
    }
}

private val haramainReciterLabel = Regex("""(?:^|\s)(?:للشيخ|الشيخ)\s+(?:د\.\s*)?(.+?)\s*(?:\(|\s+-|\s+من\s+|\s+برواية\s+|\s+رحمه\s+|\s+\d|$)""")
private val haramainMarks = Regex("""[\p{M}ـ\p{Cf}]""")
internal val haramainId = Regex("""[1-9][0-9]{0,17}""")

private fun categoryReaderName(label: String): String =
    haramainReciterLabel.find(label)?.groupValues?.get(1)?.trim() ?: label

internal fun haramainChapterKey(title: String): String {
    val arabic = title.takeWhile { it !in 'A'..'Z' && it !in 'a'..'z' && it != '|' }
    return Normalizer.normalize(arabic, Normalizer.Form.NFKD).replace(haramainMarks, "")
        .trim().removePrefix("سورة ").replace('ٱ', 'ا').replace('ى', 'ي').filter(Char::isLetterOrDigit)
}

internal fun haramainChapters(rows: List<HaramainRow>, names: Map<String, String>): Map<String, HaramainRow> =
    rows.mapNotNull { row -> names[haramainChapterKey(row.title)]?.let { it to row } }
        .groupBy({ it.first }, { it.second }).mapNotNull { (chapter, choices) ->
            choices.distinctBy { it.id }.singleOrNull()?.let { chapter to it }
        }.toMap()
