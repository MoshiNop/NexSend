package app.nexsend

import app.nexsend.bridge.ReceivedIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReceivedIndexTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun entry(n: Int, target: String = "content://media/$n") =
        ReceivedIndex.Entry("file$n.txt", "file$n.txt", n.toLong(), target, n.toLong())

    @Test
    fun keepsOnlyTheNewestEntries() {
        val index = ReceivedIndex(File(folder.root, "index.json"), limit = 3)
        for (n in 1..5) index.record(entry(n))
        assertEquals(listOf(entry(3), entry(4), entry(5)), index.entries())
    }

    @Test
    fun aListFromBeforeTheLimitIsShortened() {
        val file = File(folder.root, "index.json")
        val old = ReceivedIndex(file, limit = Int.MAX_VALUE)
        for (n in 1..ReceivedIndex.MAX_ENTRIES + 10) old.record(entry(n))

        val shown = ReceivedIndex(file).entries()
        assertEquals(ReceivedIndex.MAX_ENTRIES, shown.size)
        assertEquals(entry(ReceivedIndex.MAX_ENTRIES + 10), shown.last())
    }

    @Test
    fun aFileSavedAgainIsListedOnce() {
        val index = ReceivedIndex(File(folder.root, "index.json"))
        index.record(entry(1, "content://media/a"))
        index.record(entry(2, "content://media/b"))
        index.record(entry(3, "content://media/a"))
        assertEquals(listOf("file2.txt", "file3.txt"), index.entries().map { it.name })
    }

    @Test
    fun removingAndClearingLeaveTheSavedFilesAlone() {
        val saved = folder.newFile("saved.txt").apply { writeText("kept") }
        val file = File(folder.root, "index.json")
        val index = ReceivedIndex(file)
        index.record(entry(1))
        index.record(entry(2, saved.absolutePath))

        index.removeTargets(setOf("content://media/1"))
        assertEquals(listOf(saved.absolutePath), index.entries().map { it.target })

        index.clear()
        assertTrue(ReceivedIndex(file).entries().isEmpty())
        assertEquals("kept", saved.readText())
    }
}
