package com.hyperdm.app.features.homepage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hyperdm.app.features.linkgrabber.LinkUrlParser
import com.hyperdm.browser.manage.Bookmark
import com.hyperdm.browser.manage.BookmarkPersistence
import com.hyperdm.browser.manage.HistoryEntry
import com.hyperdm.browser.manage.HistoryPersistence
import com.hyperdm.core.network.HttpClient
import com.hyperdm.core.network.RequestContext
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadJobRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.UUID
import javax.inject.Inject

@HiltViewModel
class HomepageViewModel @Inject constructor(
    @ApplicationContext context: Context,
    private val bookmarkPersistence: BookmarkPersistence,
    private val httpClient: HttpClient,
    private val downloadJobRepository: DownloadJobRepository,
    private val historyPersistence: HistoryPersistence,
) : ViewModel() {

    private val store = HomepageStore(context)
    private val shortcutsFlow = MutableStateFlow(store.loadShortcuts())
    val shortcuts: StateFlow<List<HomepageShortcut>> = shortcutsFlow.asStateFlow()

    private val _simpleHomepage = MutableStateFlow(store.simpleHomepage())
    val simpleHomepage: StateFlow<Boolean> = _simpleHomepage.asStateFlow()

    private val _bookmarks = MutableStateFlow<List<Bookmark>>(emptyList())
    val bookmarks: StateFlow<List<Bookmark>> = _bookmarks.asStateFlow()

    /** The three most recently touched transfers, newest first. */
    val recentDownloads: StateFlow<List<DownloadJob>> = downloadJobRepository.observeAll()
        .map { jobs -> jobs.sortedByDescending { it.updatedAt }.take(RECENT_DOWNLOAD_LIMIT) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _recentHistory = MutableStateFlow<List<HistoryEntry>>(emptyList())

    /** The four most recent committed visits, newest first. */
    val recentHistory: StateFlow<List<HistoryEntry>> = _recentHistory.asStateFlow()

    private val iconCache = LruCache<String, Bitmap>(24)

    init {
        viewModelScope.launch { HomepageStore.revision.collect { reloadShortcuts() } }
        refreshBookmarks()
        refreshRecentHistory()
    }

    /** Re-reads the persisted history off the main thread; safe to call on every resume. */
    fun refreshRecentHistory() {
        viewModelScope.launch(Dispatchers.IO) {
            _recentHistory.value = runCatching {
                historyPersistence.loadAllSuspend()
                    .sortedByDescending { it.visitedAtEpochMs }
                    .take(RECENT_HISTORY_LIMIT)
            }.getOrDefault(emptyList())
        }
    }

    fun reloadShortcuts() {
        shortcutsFlow.value = store.loadShortcuts()
    }

    fun refreshBookmarks() {
        viewModelScope.launch(Dispatchers.IO) {
            _bookmarks.value = runCatching {
                bookmarkPersistence.loadAllSuspend().sortedByDescending { it.savedAtEpochMs }
            }.getOrDefault(emptyList())
        }
    }

    fun setSimpleHomepage(enabled: Boolean) {
        store.setSimpleHomepage(enabled)
        _simpleHomepage.value = enabled
    }

    fun addShortcut(
        title: String,
        kind: ShortcutKind,
        value: String,
        customIconUrl: String? = null,
        bookmarkId: String? = null,
    ): Boolean {
        val normalizedValue = when (kind) {
            ShortcutKind.WEBSITE, ShortcutKind.BOOKMARK -> LinkUrlParser.normalize(value) ?: return false
            ShortcutKind.INTERNAL_SCREEN -> InternalScreenTarget.fromId(value)?.id ?: return false
        }
        val cleanTitle = when (kind) {
            ShortcutKind.WEBSITE -> LinkFileNameHost.titleFor(normalizedValue, title)
            else -> title.trim().ifBlank { value.trim() }
        }
        val next = ShortcutListLogic.add(
            shortcutsFlow.value,
            HomepageShortcut(
                id = UUID.randomUUID().toString(),
                title = cleanTitle,
                kind = kind,
                value = normalizedValue,
                customIconUrl = customIconUrl?.trim()?.takeIf { it.isNotEmpty() },
                bookmarkId = bookmarkId,
            ),
        )
        return commitIfChanged(next)
    }

    fun updateShortcut(id: String, title: String, value: String, customIconUrl: String?): Boolean {
        val next = ShortcutListLogic.update(shortcutsFlow.value, id, title, value, customIconUrl)
        return commitIfChanged(next)
    }

    fun removeShortcuts(ids: Set<String>) {
        val next = ShortcutListLogic.removeMany(shortcutsFlow.value, ids)
        if (next.size != shortcutsFlow.value.size) commit(next)
    }

    fun moveBy(id: String, delta: Int) {
        commit(ShortcutListLogic.moveBy(shortcutsFlow.value, id, delta))
    }

    fun move(fromIndex: Int, toIndex: Int) {
        commit(ShortcutListLogic.move(shortcutsFlow.value, fromIndex, toIndex))
    }

    fun moveToTop(id: String) {
        commit(ShortcutListLogic.moveToTop(shortcutsFlow.value, id))
    }

    private fun commitIfChanged(next: List<HomepageShortcut>): Boolean {
        if (next == shortcutsFlow.value) return false
        commit(next)
        return true
    }

    private fun commit(next: List<HomepageShortcut>) {
        store.saveShortcuts(next)
        shortcutsFlow.value = next.take(ShortcutListLogic.MAX_SHORTCUTS)
    }

    /** Resolves live bookmark data (title/url) for bookmark-backed shortcuts. */
    fun resolvedBookmarkTarget(shortcut: HomepageShortcut): Pair<String, String> {
        if (shortcut.kind != ShortcutKind.BOOKMARK) return shortcut.title to shortcut.value
        val match = bookmarkIdMatch(shortcut)
        return if (match != null) match.title to match.sourceUrl else shortcut.title to shortcut.value
    }

    private fun bookmarkIdMatch(shortcut: HomepageShortcut): Bookmark? {
        val all = _bookmarks.value
        shortcut.bookmarkId?.let { bid -> all.firstOrNull { it.id == bid }?.let { return it } }
        return all.firstOrNull { it.sourceUrl == shortcut.value }
    }

    fun internalTarget(shortcut: HomepageShortcut): InternalScreenTarget? = shortcut.internalTarget

    /** Icon URL candidates: custom icon first, else the website's `/favicon.ico` (2.3.1). */
    fun candidateIconUrls(shortcut: HomepageShortcut): List<String> {
        val urls = LinkedHashSet<String>()
        shortcut.customIconUrl?.takeIf { it.isNotBlank() }?.let(urls::add)
        if (shortcut.kind == ShortcutKind.WEBSITE || shortcut.kind == ShortcutKind.BOOKMARK) {
            val cleanUrl = if (shortcut.kind == ShortcutKind.BOOKMARK) resolvedBookmarkTarget(shortcut).second else shortcut.value
            runCatching { java.net.URI(cleanUrl) }.getOrNull()?.let { uri ->
                if (uri.scheme != null && uri.host != null) urls += "${uri.scheme}://${uri.host}/favicon.ico"
            }
        }
        return urls.toList()
    }

    suspend fun loadIconBitmap(url: String): Bitmap? = withContext(Dispatchers.IO) {
        iconCache.get(url)?.let { return@withContext it }
        val bmp = runCatching {
            httpClient.withTransferResponse(ctx = RequestContext(url = url), offset = 0) { response ->
                val stream = response.body?.byteStream() ?: return@withTransferResponse null
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                var total = 0L
                while (total < 1024L * 1024L) {
                    val n = stream.read(buffer, 0, minOf(buffer.size.toLong(), 1024L * 1024L - total).toInt())
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    total += n
                }
                val bytes = out.toByteArray()
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }
        }.getOrNull()
        if (bmp != null) iconCache.put(url, bmp)
        bmp
    }

    private companion object {
        const val RECENT_DOWNLOAD_LIMIT = 3
        const val RECENT_HISTORY_LIMIT = 4
    }

    private object LinkFileNameHost {
        fun titleFor(url: String, rawTitle: String): String {
            val t = rawTitle.trim()
            if (t.isNotEmpty()) return t.take(120)
            return runCatching { java.net.URI(url).host }.getOrNull() ?: url.take(40)
        }
    }
}
