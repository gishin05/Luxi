package tachiyomi.domain.chapter.service

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga

@Execution(ExecutionMode.CONCURRENT)
class ChapterSortTest {

    @Test
    fun `newly uploaded lower chapter stays arranged below latest under source sorting`() {
        val manga = Manga.create().copy(
            chapterFlags = Manga.CHAPTER_SORTING_SOURCE or Manga.CHAPTER_SORT_DESC,
        )
        val chapters = listOf(
            chapter(number = 96.0, sourceOrder = 0L),
            chapter(number = 99.0, sourceOrder = 1L),
            chapter(number = 98.0, sourceOrder = 2L),
            chapter(number = 97.0, sourceOrder = 3L),
        )

        val sorted = chapters.sortedWith(getChapterSort(manga))
        sorted.map { it.chapterNumber } shouldBe listOf(99.0, 98.0, 97.0, 96.0)
    }

    @Test
    fun `ascending order arranges chapters from lowest to highest`() {
        val manga = Manga.create().copy(
            chapterFlags = Manga.CHAPTER_SORTING_SOURCE or Manga.CHAPTER_SORT_ASC,
        )
        val chapters = listOf(
            chapter(number = 96.0, sourceOrder = 0L),
            chapter(number = 99.0, sourceOrder = 1L),
            chapter(number = 98.0, sourceOrder = 2L),
            chapter(number = 97.0, sourceOrder = 3L),
        )

        val sorted = chapters.sortedWith(getChapterSort(manga))
        sorted.map { it.chapterNumber } shouldBe listOf(96.0, 97.0, 98.0, 99.0)
    }

    @Test
    fun `duplicate chapter numbers tie-break by source order and mixed unrecognized stay transitive`() {
        val manga = Manga.create().copy(
            chapterFlags = Manga.CHAPTER_SORTING_NUMBER or Manga.CHAPTER_SORT_DESC,
        )
        val chapters = listOf(
            chapter(number = 96.0, sourceOrder = 3L),
            chapter(number = -1.0, sourceOrder = 1L),
            chapter(number = 99.0, sourceOrder = 2L),
            chapter(number = 96.0, sourceOrder = 0L),
        )

        val sorted = chapters.sortedWith(getChapterSort(manga))
        sorted.map { it.chapterNumber to it.sourceOrder } shouldBe listOf(
            99.0 to 2L,
            96.0 to 0L,
            96.0 to 3L,
            -1.0 to 1L,
        )
    }

    private fun chapter(number: Double, sourceOrder: Long) = Chapter.create().copy(
        chapterNumber = number,
        sourceOrder = sourceOrder,
    )
}
