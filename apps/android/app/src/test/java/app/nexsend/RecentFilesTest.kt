package app.nexsend

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Environment
import android.provider.MediaStore
import app.nexsend.bridge.FileCategory
import app.nexsend.bridge.FileSortOption
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.RecentFileUiModel
import app.nexsend.bridge.RecentFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** Runs the real queries on a small copy of the system's file index. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RecentFilesTest {

    /** Answers like the system's index, but, like Android 10 and earlier, ignores the limit. */
    class FakeMediaIndex : ContentProvider() {
        lateinit var db: SQLiteDatabase

        override fun onCreate(): Boolean {
            db = SQLiteDatabase.create(null)
            db.execSQL(
                "CREATE TABLE files (_id INTEGER PRIMARY KEY, _display_name TEXT, _size INTEGER, " +
                    "date_modified INTEGER, _data TEXT, media_type INTEGER, mime_type TEXT)",
            )
            return true
        }

        override fun query(uri: Uri, columns: Array<String>?, args: Bundle?, signal: CancellationSignal?): Cursor =
            db.query(
                "files",
                columns,
                args?.getString(ContentResolver.QUERY_ARG_SQL_SELECTION),
                args?.getStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS),
                null,
                null,
                args?.getString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER),
            )

        override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? = null
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, s: String?, a: Array<String>?): Int = 0
        override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?): Int = 0
    }

    private lateinit var index: FakeMediaIndex
    private lateinit var resolver: ContentResolver
    private var nextId = 1L

    @Before
    fun setUp() {
        index = Robolectric.buildContentProvider(FakeMediaIndex::class.java).create(MediaStore.AUTHORITY).get()
        resolver = (RuntimeEnvironment.getApplication() as Context).contentResolver
    }

    private fun add(path: String, type: Int = 0, modified: Long = nextId, size: Long = 10, name: String? = path.substringAfterLast('/'), root: String = ROOT): Long {
        val id = nextId++
        index.db.insertOrThrow(
            "files",
            null,
            ContentValues().apply {
                put("_id", id)
                put("_display_name", name)
                put("_size", size)
                put("date_modified", modified)
                put("_data", "$root/$path")
                put("media_type", type)
            },
        )
        return id
    }

    private fun shown(filter: String, received: List<RecentFileUiModel> = emptyList()): List<String> =
        RecentFiles.toShow(RecentFiles.read(resolver, received), filter, "", FileSortOption.DATE_DESC).map { it.name }

    private fun received(uri: String = "", path: String = "") =
        RecentFileUiModel("rx", "x", "Received", 1, path, uri, 0)

    @Test
    fun everyFilterShowsItsOwnKindAndNothingElse() {
        add("DCIM/Camera/a.jpg", IMAGE)
        add("Movies/b.mp4", VIDEO)
        add("Music/c.mp3", AUDIO)
        add("Download/d.PDF", DOCUMENT)
        add("Documents/e.docx")
        add("Download/f.apk")
        add("Download/g.tar.gz")

        assertEquals(listOf("a.jpg"), shown("Photos"))
        assertEquals(listOf("b.mp4"), shown("Videos"))
        assertEquals(listOf("c.mp3"), shown("Audio"))
        assertEquals(listOf("e.docx", "d.PDF"), shown("Documents"))
        assertEquals(listOf("f.apk"), shown("Apps"))
        assertEquals(listOf("g.tar.gz"), shown("Archives"))
        assertEquals(listOf("g.tar.gz", "f.apk", "e.docx", "d.PDF", "c.mp3", "b.mp4", "a.jpg"), shown("All"))
    }

    @Test
    fun manyNewPhotosDoNotEmptyTheOtherFilters() {
        add("Documents/old.pdf", modified = 1)
        for (n in 1..150) add("DCIM/p$n.jpg", IMAGE, modified = 1000L + n)

        assertEquals(listOf("old.pdf"), shown("Documents"))
        assertEquals(RecentFiles.LIMIT, shown("Photos").size)
        assertEquals("p150.jpg", shown("Photos").first())
        assertEquals(RecentFiles.LIMIT, shown("All").size)
        assertTrue("old.pdf" !in shown("All"))
    }

    @Test
    fun hiddenPrivateEmptyAndUnknownFilesAreLeftOut() {
        add("DCIM/.thumbnails/t.jpg", IMAGE)
        add("Android/data/com.example/files/x.pdf")
        add("Android/obb/com.example/y.zip")
        add("Download/empty.pdf", size = 0)
        add("Download/noextension")
        add("Download/zip")
        add("Android/media/com.whatsapp/WhatsApp Documents/kept.pdf")

        assertEquals(listOf("kept.pdf"), shown("All"))
    }

    @Test
    fun aFolderNamedLikeAFileIsLeftOut() {
        val storage = Environment.getExternalStorageDirectory()
        File(storage, "backup.zip").mkdirs()
        add("backup.zip", size = 4096, root = storage.path)
        add("real.zip", root = storage.path)

        assertEquals(listOf("real.zip"), shown("Archives"))
    }

    @Test
    fun receivedFilesAreNotListedTwice() {
        val photo = add("Pictures/NexSend/a.jpg", IMAGE)
        val doc = add("Download/NexSend/b.pdf")
        add("Download/NexSend/c.pdf")
        add("Chosen/d.pdf", root = Environment.getExternalStorageDirectory().path)
        add("Download/e.pdf")

        val received = listOf(
            received(uri = "content://media/external/images/media/$photo"),
            received(uri = "content://media/external_primary/downloads/$doc"),
            received(path = "$ROOT/Download/NexSend/c.pdf"),
            received(uri = "content://com.android.externalstorage.documents/tree/primary%3AChosen/document/primary%3AChosen%2Fd.pdf"),
        )
        assertEquals(listOf("e.pdf"), shown("All", received))
    }

    @Test
    fun entriesCarryWhatOpeningAndDeletingNeed() {
        val photo = add("DCIM/a.jpg", IMAGE, modified = 1_700_000_000)
        val doc = add("Download/b.pdf", name = null, modified = 1_600_000_000)

        val files = RecentFiles.read(resolver, emptyList())
        assertEquals(
            listOf("content://media/external/images/media/$photo", "content://media/external/file/$doc"),
            files.map { it.contentUriString },
        )
        assertEquals(listOf("a.jpg", "b.pdf"), files.map { it.name })
        assertEquals(1_700_000_000_000L, files.first().modifiedMs)
        assertEquals(files.size, files.map { it.id }.toSet().size)
    }

    @Test
    fun sortingAndSearchWorkOnTheNewestFiles() {
        val files = (1..120).map {
            RecentFileUiModel("f$it", "Report $it.pdf", "Documents", (1000 - it).toLong(), "", "", it, it.toLong())
        }
        val largest = RecentFiles.toShow(files, "Documents", "", FileSortOption.SIZE_DESC)
        assertEquals(RecentFiles.LIMIT, largest.size)
        assertEquals("Report 21.pdf", largest.first().name)
        assertEquals(listOf("Report 7.pdf"), RecentFiles.toShow(files, "All", " report 7. ", FileSortOption.NAME_ASC).map { it.name })
    }

    @Test
    fun receivedFilesGoByTheirName() {
        val kinds = listOf("a.HEIC", "b.mov", "c.opus", "d.xapk", "e.7z", "f.txt", "g.unknown", "noext").map {
            FileCategory.of(received().copy(name = it))
        }
        assertEquals(
            listOf(
                FileCategory.Photos, FileCategory.Videos, FileCategory.Audio, FileCategory.Apps,
                FileCategory.Archives, FileCategory.Documents, FileCategory.Documents, FileCategory.Documents,
            ),
            kinds,
        )
    }

    @Test
    fun aNewVaultPinNeedsSixDigitsAndOldOnesStillOpen() {
        assertEquals(6, NexSendAndroidBridge.vaultPinMinLength(vaultExists = false))
        assertEquals(4, NexSendAndroidBridge.vaultPinMinLength(vaultExists = true))
    }

    private companion object {
        const val ROOT = "/storage/emulated/0"
        const val IMAGE = MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE
        const val VIDEO = MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
        const val AUDIO = MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO
        const val DOCUMENT = MediaStore.Files.FileColumns.MEDIA_TYPE_DOCUMENT
    }
}
