package app.nexsend

import app.nexsend.bridge.TransferredFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The picture beside a file in a transfer comes from the right file, or from none. */
class TransferredFilesTest {
    @Test
    fun aSentFileIsFoundByItsNameInTheQueue() {
        val files = TransferredFiles(listOf("IMG_1.jpg" to "/cache/staged_send/7/IMG_1.jpg", "Trip/IMG_2.jpg" to "/cache/x2"))
        assertEquals("/cache/staged_send/7/IMG_1.jpg", files.pathOf("IMG_1.jpg"))
        assertEquals("/cache/x2", files.pathOf("Trip/IMG_2.jpg"))
        assertNull(files.pathOf("IMG_3.jpg"))
    }

    @Test
    fun aReceivedFileIsFoundWhereItWasSaved() {
        val saved = "/data/incoming/photo (2).jpg"
        assertEquals("content://media/9", TransferredFiles(listOf(saved to "content://media/9")).pathOf("photo.jpg"))
        val own = TransferredFiles(listOf("/in/photo (2).jpg" to "b", "/in/photo.jpg" to "a"))
        assertEquals("a", own.pathOf("photo.jpg"))
        assertEquals("b", own.pathOf("photo (2).jpg"))
    }

    @Test
    fun filesWithTheSameNameAreToldApartByFolder() {
        val files = TransferredFiles(listOf("/in/Trip/day1/a.jpg" to "1", "C:\\in\\Trip\\day2\\a.jpg" to "2"))
        assertEquals("1", files.pathOf("Trip/day1/a.jpg"))
        assertEquals("2", files.pathOf("Trip/day2/a.jpg"))
        assertNull("no picture is better than a wrong one", files.pathOf("a.jpg"))
    }
}
