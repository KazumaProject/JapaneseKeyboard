package com.kazumaproject.markdownhelperkeyboard.repository

import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWord
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWordDao
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class UserDictionaryRepositoryPrefixSearchTest {

    @Test
    fun asciiCaseInsensitivePrefixMatchesDaoLikeSemantics() {
        runBlocking {
            val dao = mock<UserWordDao>()
            val github = UserWord(id = 1, word = "開発", reading = "GitHub", posIndex = 0, posScore = 100)
            val camel = UserWord(id = 2, word = "テスト", reading = "gitLab", posIndex = 0, posScore = 100)
            val mixed = UserWord(id = 3, word = "混在", reading = "あGit", posIndex = 0, posScore = 100)
            val titleCase = UserWord(id = 4, word = "ジャングル", reading = "\u01C5ungla", posIndex = 0, posScore = 100)

            whenever(dao.getAllSuspend()).thenReturn(listOf(github, camel, mixed, titleCase))
            whenever(dao.searchByReadingPrefixSuspend("git", 10)).thenReturn(listOf(github, camel))
            whenever(dao.searchByReadingPrefixSuspend("GITL", 10)).thenReturn(listOf(camel))
            whenever(dao.searchByReadingPrefixSuspend("あgit", 10)).thenReturn(listOf(mixed))
            whenever(dao.searchByReadingPrefixSuspend("\u01C5u", 10)).thenReturn(listOf(titleCase))
            whenever(dao.searchByReadingPrefixSuspend("%Hub", 10)).thenReturn(listOf(github))

            val repo = UserDictionaryRepository(dao)

            assertEquals(listOf(github, camel), repo.searchByReadingPrefixSuspend("git", 10))
            assertEquals(listOf(camel), repo.searchByReadingPrefixSuspend("GITL", 10))
            assertEquals(listOf(mixed), repo.searchByReadingPrefixSuspend("あgit", 10))
            assertEquals(listOf(titleCase), repo.searchByReadingPrefixSuspend("\u01C5u", 10))
            assertEquals(listOf(github), repo.searchByReadingPrefixSuspend("%Hub", 10))
            assertTrue(repo.searchByReadingPrefixSuspend("とう", 10).isEmpty())
            verify(dao, never()).searchByReadingPrefixSuspend("とう", 10)
        }
    }

    @Test
    fun emptyDictionarySkipsDaoEvenForWildcardPrefix() {
        runBlocking {
            val dao = mock<UserWordDao>()
            whenever(dao.getAllSuspend()).thenReturn(emptyList())

            val repo = UserDictionaryRepository(dao)

            assertTrue(repo.searchByReadingPrefixSuspend("%", 10).isEmpty())
            verify(dao, never()).searchByReadingPrefixSuspend("%", 10)
        }
    }
}
