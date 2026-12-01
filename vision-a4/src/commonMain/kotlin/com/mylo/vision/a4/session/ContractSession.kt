package com.mylo.vision.a4.session

import com.mylo.vision.a4.model.DocumentOutputMode
import com.mylo.vision.a4.model.ImageFormat
import com.mylo.vision.a4.model.PageOrientation
import com.mylo.vision.a4.model.PageQuality
import com.mylo.vision.a4.model.ScannedContract
import com.mylo.vision.a4.model.ScannedPage
import com.mylo.vision.a4.model.TextLineDirection
import com.mylo.vision.a4.storage.FilePageStore
import com.mylo.vision.a4.storage.FileIo
import com.mylo.vision.a4.storage.InMemoryPageStore
import com.mylo.vision.a4.storage.PageStorage
import com.mylo.vision.a4.storage.PageStore
import com.mylo.vision.a4.storage.platformFileIo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.random.Random

/** Everything needed to add a processed page. */
public class NewPage(
    public val image: ByteArray,
    public val width: Int,
    public val height: Int,
    public val orientation: PageOrientation,
    public val quality: PageQuality,
    public val format: ImageFormat,
    public val outputMode: DocumentOutputMode,
    public val thumbnail: ByteArray,
    public val textLines: TextLineDirection,
    public val isUncropped: Boolean = false,
    public val original: ByteArray? = null,
    /** Page position inside [image] in pixels (null = the whole image). */
    public val pageBounds: com.mylo.vision.model.Rect? = null,
    /** Recognised document type id (null = unknown / recognition off). */
    public val documentType: String? = null,
    public val documentTypeScore: Float = 0f,
    /** Clockwise rotation already applied to make the recognised page upright. */
    public val autoRotatedDegrees: Int = 0,
)

public class SessionException(message: String) : IllegalStateException(message)

/**
 * The pages of one contract being scanned: order, stable ids, storage, lifecycle.
 *
 * Lifecycle: OPEN → (complete → COMPLETED, files kept until `ScannedContract.release()`) or
 * (cancel → CANCELLED, files deleted immediately). Mutations after that throw [SessionException].
 *
 * The page list is an immutable snapshot published through [pages]; mutations are atomic
 * (compare-and-set), so readers on any thread always see a consistent list.
 */
public class ContractSession(
    public val maxPages: Int = 100,
    storage: PageStorage = PageStorage.Memory,
    private val clock: () -> Long,
    public val id: String = newId(),
    io: FileIo? = null,
) {
    private enum class Phase { OPEN, COMPLETED, CANCELLED }

    public val store: PageStore = when (storage) {
        PageStorage.Memory -> InMemoryPageStore()
        is PageStorage.Directory -> {
            val fileIo = io ?: platformFileIo()
            if (storage.deleteStaleSessions) {
                fileIo.list(storage.rootDirectory).filter { it.startsWith(DIR_PREFIX) && it != DIR_PREFIX + id }
                    .forEach { fileIo.deleteRecursively("${storage.rootDirectory}/$it") }
            }
            FilePageStore("${storage.rootDirectory}/$DIR_PREFIX$id", fileIo)
        }
    }
    public val createdAt: Long = clock()
    private var phase = Phase.OPEN
    private val _pages = MutableStateFlow<List<ScannedPage>>(emptyList())
    public val pages: StateFlow<List<ScannedPage>> = _pages.asStateFlow()

    public val pageCount: Int get() = _pages.value.size
    public val isOpen: Boolean get() = phase == Phase.OPEN
    public val isFull: Boolean get() = pageCount >= maxPages

    /** Appends a page (or inserts at [index]). */
    public fun addPage(page: NewPage, index: Int? = null): ScannedPage {
        checkOpen()
        if (isFull) throw SessionException("Maximum of $maxPages pages reached")
        val stored = store(page)
        _pages.update { list ->
            val i = (index ?: list.size).coerceIn(0, list.size)
            list.toMutableList().apply { add(i, stored) }
        }
        return stored
    }

    /** Replaces page [pageId] in place (same position, new id). */
    public fun replacePage(pageId: String, page: NewPage): ScannedPage {
        checkOpen()
        val old = find(pageId)
        val stored = store(page)
        _pages.update { list -> list.map { if (it.id == pageId) stored else it } }
        deleteFiles(old)
        return stored
    }

    public fun removePage(pageId: String) {
        checkOpen()
        val old = find(pageId)
        _pages.update { list -> list.filterNot { it.id == pageId } }
        deleteFiles(old)
    }

    /** New order; [pageIds] must be a permutation of the current page ids. */
    public fun reorderPages(pageIds: List<String>) {
        checkOpen()
        _pages.update { list ->
            require(pageIds.size == list.size && pageIds.toSet() == list.map { it.id }.toSet()) { "pageIds must be a permutation of the current pages" }
            val byId = list.associateBy { it.id }
            pageIds.map { byId.getValue(it) }
        }
    }

    public fun movePage(pageId: String, toIndex: Int) {
        val ids = _pages.value.map { it.id }.toMutableList()
        require(ids.remove(pageId)) { "Unknown page $pageId" }
        ids.add(toIndex.coerceIn(0, ids.size), pageId)
        reorderPages(ids)
    }

    /** Swaps the stored image of [pageId] (e.g. after a rotation), keeping its id and position. */
    public fun updatePageImage(
        pageId: String, image: ByteArray, width: Int, height: Int, orientation: PageOrientation, thumbnail: ByteArray,
        pageBounds: com.mylo.vision.model.Rect? = null,
    ) {
        checkOpen()
        val old = find(pageId)
        val key = newKey("img")
        store.put(key, image)
        _pages.update { list ->
            list.map {
                if (it.id != pageId) it
                else it.copy(width = width, height = height, orientation = orientation, thumbnail = thumbnail, imageKey = key,
                    pageBounds = pageBounds ?: com.mylo.vision.model.Rect(0f, 0f, width.toFloat(), height.toFloat()))
            }
        }
        store.remove(old.imageKey)
    }

    public fun getPages(): List<ScannedPage> = _pages.value
    public fun getPage(pageId: String): ScannedPage? = _pages.value.firstOrNull { it.id == pageId }

    /** Closes the session and hands the pages over; files stay until [ScannedContract.release]. */
    public fun complete(): ScannedContract {
        checkOpen()
        phase = Phase.COMPLETED
        return ScannedContract(id, _pages.value, createdAt) { store.clear() }
    }

    /** Discards the session and deletes every stored page immediately. Idempotent. */
    public fun cancel() {
        if (phase == Phase.CANCELLED) return
        val wasOpen = phase == Phase.OPEN
        phase = Phase.CANCELLED
        _pages.value = emptyList()
        if (wasOpen) store.clear()
    }

    private fun store(page: NewPage): ScannedPage {
        val imageKey = newKey("img")
        val originalKey = page.original?.let { newKey("orig") }
        try {
            store.put(imageKey, page.image)
            if (originalKey != null) store.put(originalKey, page.original!!)
        } catch (t: Throwable) {
            store.remove(imageKey); originalKey?.let(store::remove)
            throw t
        }
        return ScannedPage(
            newId(), page.width, page.height, page.orientation, page.quality, page.format, page.outputMode,
            page.thumbnail, page.textLines, page.isUncropped, imageKey, originalKey, store,
            page.pageBounds ?: com.mylo.vision.model.Rect(0f, 0f, page.width.toFloat(), page.height.toFloat()),
            page.documentType, page.documentTypeScore, page.autoRotatedDegrees,
        )
    }

    private fun deleteFiles(p: ScannedPage) {
        store.remove(p.imageKey); p.originalKey?.let(store::remove)
    }

    private fun find(pageId: String): ScannedPage = getPage(pageId) ?: throw NoSuchElementException("Unknown page $pageId")

    private fun checkOpen() {
        if (phase != Phase.OPEN) throw SessionException("Session is ${phase.name.lowercase()}")
    }

    public companion object {
        internal const val DIR_PREFIX = "a4-session-"

        /** Random 128-bit hex id (not derived from content or time). */
        public fun newId(): String {
            val r = Random.Default
            return buildString { repeat(32) { append("0123456789abcdef"[r.nextInt(16)]) } }
        }

        private fun newKey(kind: String) = "$kind-${newId()}"
    }
}
