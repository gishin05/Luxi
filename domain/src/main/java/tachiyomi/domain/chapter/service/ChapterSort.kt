package tachiyomi.domain.chapter.service

import tachiyomi.core.common.util.lang.compareToWithCollator
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga

fun getChapterSort(
    manga: Manga,
    sortDescending: Boolean = manga.sortDescending(),
): (
    Chapter,
    Chapter,
) -> Int {
    return when (manga.sorting) {
        Manga.CHAPTER_SORTING_SOURCE,
        Manga.CHAPTER_SORTING_NUMBER,
        -> { c1, c2 -> compareByNumberThenSource(c1, c2, sortDescending) }
        Manga.CHAPTER_SORTING_UPLOAD_DATE -> when (sortDescending) {
            true -> { c1, c2 -> compareValues(c2.dateUpload, c1.dateUpload) }
            false -> { c1, c2 -> compareValues(c1.dateUpload, c2.dateUpload) }
        }
        Manga.CHAPTER_SORTING_ALPHABET -> when (sortDescending) {
            true -> { c1, c2 -> c2.name.compareToWithCollator(c1.name) }
            false -> { c1, c2 -> c1.name.compareToWithCollator(c2.name) }
        }
        else -> throw NotImplementedError("Invalid chapter sorting method: ${manga.sorting}")
    }
}

private fun compareByNumberThenSource(c1: Chapter, c2: Chapter, sortDescending: Boolean): Int {
    val c1Recognized = c1.isRecognizedNumber
    val c2Recognized = c2.isRecognizedNumber
    if (c1Recognized && c2Recognized) {
        val byNumber = if (sortDescending) {
            c2.chapterNumber.compareTo(c1.chapterNumber)
        } else {
            c1.chapterNumber.compareTo(c2.chapterNumber)
        }
        if (byNumber != 0) return byNumber
    } else if (c1Recognized != c2Recognized) {
        return if (sortDescending) {
            if (c1Recognized) -1 else 1
        } else {
            if (c1Recognized) 1 else -1
        }
    }
    return if (sortDescending) {
        c1.sourceOrder.compareTo(c2.sourceOrder)
    } else {
        c2.sourceOrder.compareTo(c1.sourceOrder)
    }
}
