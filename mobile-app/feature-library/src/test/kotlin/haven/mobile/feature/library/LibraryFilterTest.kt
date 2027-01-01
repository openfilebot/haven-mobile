package haven.mobile.feature.library

import haven.mobile.core.domain.ArkivStatus
import haven.mobile.core.domain.ContentCacheStatus
import haven.mobile.core.domain.MediaItem
import haven.mobile.core.domain.MediaKind
import kotlinx.datetime.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Filtering was the bug that motivated rewriting this ViewModel: category selection re-emitted an
 * identical state object, `StateFlow` dropped it as a duplicate, and the chips did nothing. Now the
 * filter is a pure function over the emitted state, which is exactly what a test can pin down.
 */
class LibraryFilterTest {

    private val video = item(id = "1", title = "Founding interview", kind = MediaKind.VIDEO, day = 3)
    private val audio = item(id = "2", title = "Board call", kind = MediaKind.AUDIO, day = 5)
    private val doc = item(
        id = "3",
        title = "Charter",
        kind = MediaKind.DOCUMENT,
        day = 1,
        description = "Founding document of the archive",
    )
    private val file = item(id = "4", title = "Bundle", kind = MediaKind.FILE, day = 2)
    private val all = listOf(video, audio, doc, file)

    @Test
    fun `all category returns everything`() {
        val result = applyFilters(all, filters(category = LibraryCategory.ALL))
        assertEquals(4, result.size)
    }

    @Test
    fun `category narrows to one kind`() {
        val result = applyFilters(all, filters(category = LibraryCategory.AUDIO))
        assertEquals(listOf("2"), result.map { it.id })
    }

    @Test
    fun `newest first regardless of input order`() {
        val result = applyFilters(listOf(doc, video, file, audio), filters())
        assertEquals(listOf("2", "1", "4", "3"), result.map { it.id })
    }

    @Test
    fun `query matches the title case-insensitively`() {
        val result = applyFilters(all, filters(query = "FOUNDING"))
        assertEquals(listOf("1", "3"), result.map { it.id })
    }

    @Test
    fun `words match in any order across title and description`() {
        assertEquals(listOf(doc), applyFilters(all, filters(query = "  ARCHIVE   charter  ")))
        assertEquals(listOf(video), applyFilters(all, filters(query = "interview founding")))
        assertTrue(applyFilters(all, filters(query = "charter interview")).isEmpty())
    }

    @Test
    fun `a public type cannot combine with a locked title`() {
        val locked = video.copy(feedLocked = true)
        assertTrue(applyFilters(listOf(locked), filters(query = "video founding")).isEmpty())
    }

    @Test
    fun `query matches the description`() {
        val result = applyFilters(all, filters(query = "archive"))
        assertEquals(listOf("3"), result.map { it.id })
    }

    @Test
    fun `whitespace-only query is treated as no query`() {
        assertEquals(4, applyFilters(all, filters(query = "   ")).size)
    }

    @Test
    fun `query and category compose`() {
        // "call" matches the audio item's title, but the DOCUMENT filter excludes it.
        assertEquals(
            emptyList<String>(),
            applyFilters(all, filters(query = "call", category = LibraryCategory.DOCUMENT)).map { it.id },
        )
    }

    @Test
    fun `no match returns empty rather than everything`() {
        assertEquals(emptyList<MediaItem>(), applyFilters(all, filters(query = "zzz")))
    }

    @Test
    fun `counts cover every category and ALL totals the list`() {
        val counts = countByCategory(all)
        assertEquals(LibraryCategory.entries.size, counts.size)
        assertEquals(4, counts[LibraryCategory.ALL])
        assertEquals(1, counts[LibraryCategory.VIDEO])
        assertEquals(1, counts[LibraryCategory.AUDIO])
        assertEquals(1, counts[LibraryCategory.DOCUMENT])
        assertEquals(1, counts[LibraryCategory.FILE])
        assertEquals(0, counts[LibraryCategory.IMAGE])
    }

    @Test
    fun `counts of an empty library are all zero`() {
        val counts = countByCategory(emptyList())
        assertEquals(0, counts[LibraryCategory.ALL])
        assertEquals(0, counts[LibraryCategory.VIDEO])
    }

    @Test
    fun `the offline filter is a choice, not the default`() {
        // Parity with haven-dapp: the library shows everything accessible and badges residency per
        // item. Hiding rows that are not downloaded would misrepresent what the wallet can read.
        val resident = item(id = "r", title = "Resident", kind = MediaKind.VIDEO, day = 4, cache = ContentCacheStatus.CACHED)
        val remote = item(id = "n", title = "Remote", kind = MediaKind.VIDEO, day = 3, cache = ContentCacheStatus.UNCACHED)
        val partial = resident.copy(id = "p", contentCacheStatus = ContentCacheStatus.PARTIAL)
        val items = listOf(resident, remote, partial)

        assertEquals(3, applyFilters(items, filters()).size)
        assertEquals(
            listOf("r"),
            applyFilters(items, filters(offlineOnly = true)).map { it.id },
        )
    }

    @Test
    fun `only complete copies count as on device`() {
        assertTrue(item(id = "a", title = "A", kind = MediaKind.VIDEO, day = 1, cache = ContentCacheStatus.CACHED).isOnDevice())
        assertFalse(item(id = "b", title = "B", kind = MediaKind.VIDEO, day = 1, cache = ContentCacheStatus.PARTIAL).isOnDevice())
        assertFalse(item(id = "c", title = "C", kind = MediaKind.VIDEO, day = 1, cache = ContentCacheStatus.UNCACHED).isOnDevice())
        assertFalse(item(id = "d", title = "D", kind = MediaKind.VIDEO, day = 1, cache = ContentCacheStatus.EXPIRED).isOnDevice())
    }

    @Test
    fun `favourites filter narrows to hearted items only`() {
        // Hearts are a reader choice, like Offline: off by default, exact when on.
        val hearted = item(id = "h", title = "Hearted", kind = MediaKind.VIDEO, day = 4, favourite = true)
        val plain = item(id = "p", title = "Plain", kind = MediaKind.AUDIO, day = 5)
        val both = listOf(plain, hearted)

        assertEquals(2, applyFilters(both, filters()).size)
        assertEquals(
            listOf("h"),
            applyFilters(both, filters(favouritesOnly = true)).map { it.id },
        )
        // A hearted item whose gate later slips stays in Favourites, as a locked row:
        // the flag rides on the stamped item, the lock only governs its presentation.
        val slipped = hearted.copy(feedLocked = true)
        assertEquals(
            listOf("h"),
            applyFilters(listOf(slipped), filters(favouritesOnly = true)).map { it.id },
        )
    }

    @Test
    fun `hide-seen drops opened unhearted rows and keeps hearted ones`() {
        // Watched and not hearted is read: it leaves the feed. Hearting keeps the row.
        val hearted = item(id = "h", title = "Hearted", kind = MediaKind.VIDEO, day = 4, favourite = true)
        val watched = item(id = "w", title = "Watched", kind = MediaKind.AUDIO, day = 5)
        val fresh = item(id = "f", title = "Fresh", kind = MediaKind.DOCUMENT, day = 3)
        val all = listOf(watched, hearted, fresh)
        val seen = setOf("h", "w")

        assertEquals(
            listOf("h", "f"),
            applyFilters(all, filters(seenIds = seen, hideSeen = true)).map { it.id },
        )
        // Switch off: everything returns, seen or not.
        assertEquals(3, applyFilters(all, filters(seenIds = seen, hideSeen = false)).size)
        // Unhearting a seen item drops it too — the heart was the only thing keeping it.
        assertEquals(
            listOf("f"),
            applyFilters(all.map { it.copy(isFavourite = false) }, filters(seenIds = seen, hideSeen = true)).map { it.id },
        )
    }

    @Test
    fun `search matches publisher on unlocked rows only`() {
        // Publisher search (owner address / creator handle) is unlocked-only:
        // a locked row must never match by owner — that would oracle redacted
        // metadata one yes/no at a time, exactly like title search.
        val mira = item(id = "m", title = "Deep dive", kind = MediaKind.VIDEO, day = 5, owner = "0xMiraPublisher", creatorHandle = "mira")
        val other = item(id = "o", title = "Other cut", kind = MediaKind.VIDEO, day = 4, owner = "0xOther")
        val lockedMira = item(id = "L", title = "Hidden", kind = MediaKind.VIDEO, day = 6, locked = true, owner = "0xMiraPublisher")
        val all = listOf(mira, other, lockedMira)

        assertEquals(listOf("m"), applyFilters(all, filters(query = "mira")).map { it.id })
        assertEquals(listOf("m"), applyFilters(all, filters(query = "0xmira")).map { it.id })
        assertEquals(listOf("o"), applyFilters(all, filters(query = "0xother")).map { it.id })
    }

    @Test
    fun `following-only narrows to followed publishers`() {
        val followed = item(id = "f", title = "F", kind = MediaKind.VIDEO, day = 5, owner = "0xAAA")
        val plain = item(id = "p", title = "P", kind = MediaKind.VIDEO, day = 6, owner = "0xBBB")
        val both = listOf(followed, plain)

        assertEquals(
            listOf("f"),
            applyFilters(both, filters(followingOnly = true, followedOwners = setOf("0xaaa"))).map { it.id },
        )
        assertEquals(
            2,
            applyFilters(both, filters(followingOnly = false, followedOwners = setOf("0xaaa"))).size,
        )
    }

    @Test
    fun `blocked publishers leave the feed entirely`() {
        val blocked = item(id = "b", title = "B", kind = MediaKind.VIDEO, day = 5, owner = "0xAAA")
        val plain = item(id = "p", title = "P", kind = MediaKind.VIDEO, day = 6, owner = "0xBBB")
        assertEquals(
            listOf("p"),
            applyFilters(listOf(blocked, plain), filters(blockedOwners = setOf("0xaaa"))).map { it.id },
        )
    }

    private fun filters(
        query: String = "",
        category: LibraryCategory = LibraryCategory.ALL,
        offlineOnly: Boolean = false,
        favouritesOnly: Boolean = false,
        hiddenIds: Set<String> = emptySet(),
        showHidden: Boolean = false,
        onlyHeld: Boolean = false,
        allowedKinds: Set<MediaKind> = MediaKind.entries.toSet(),
        seenIds: Set<String> = emptySet(),
        hideSeen: Boolean = false,
        followingOnly: Boolean = false,
        followedOwners: Set<String> = emptySet(),
        blockedOwners: Set<String> = emptySet(),
    ) = Filters(
        query = query,
        category = category,
        offlineOnly = offlineOnly,
        favouritesOnly = favouritesOnly,
        hiddenIds = hiddenIds,
        showHidden = showHidden,
        onlyHeld = onlyHeld,
        allowedKinds = allowedKinds,
        seenIds = seenIds,
        hideSeen = hideSeen,
        followingOnly = followingOnly,
        followedOwners = followedOwners,
        blockedOwners = blockedOwners,
    )

    @Test
    fun `holdings-only feed hides locked rows entirely`() {
        // The Settings switch: off by default the whole catalogue shows, locked
        // included; on, only what the wallet holds remains — even a locked row
        // the reader hearted earlier, which Favourites alone would keep.
        val locked = item(id = "L", title = "Secret screening", kind = MediaKind.VIDEO, day = 6, locked = true, favourite = true)
        val open = item(id = "O", title = "Open screening", kind = MediaKind.VIDEO, day = 5)
        val both = listOf(locked, open)

        assertEquals(2, applyFilters(both, filters()).size)
        assertEquals(
            listOf("O"),
            applyFilters(both, filters(onlyHeld = true)).map { it.id },
        )
        assertEquals(
            emptyList<String>(),
            applyFilters(both, filters(onlyHeld = true, favouritesOnly = true)).map { it.id },
        )
    }

    @Test
    fun `media-kind setting narrows the feed and composes with the chip`() {
        // Default is everything on. Switching AUDIO off in Settings removes the
        // audio row even under ALL, and the Audio chip then finds nothing —
        // the setting is a ceiling, the chip a narrowing within it.
        val kinds = setOf(MediaKind.VIDEO, MediaKind.DOCUMENT, MediaKind.FILE)
        assertEquals(4, applyFilters(all, filters()).size)
        assertEquals(
            listOf("1", "4", "3"),
            applyFilters(all, filters(allowedKinds = kinds)).map { it.id },
        )
        assertEquals(
            emptyList<String>(),
            applyFilters(all, filters(category = LibraryCategory.AUDIO, allowedKinds = kinds)).map { it.id },
        )
    }

    @Test
    fun `hidden items leave the list by default`() {
        val result = applyFilters(all, filters(hiddenIds = setOf("2", "4")))
        assertEquals(listOf("1", "3"), result.map { it.id })
    }

    @Test
    fun `showHidden brings hidden items back in newest-first order`() {
        val result = applyFilters(all, filters(hiddenIds = setOf("2"), showHidden = true))
        assertEquals(listOf("2", "1", "4", "3"), result.map { it.id })
    }

    @Test
    fun `a locked item is never matched by its title`() {
        // Locked rows show their media type only, so search must not become a title
        // oracle: the title needle finds nothing, the type label finds the row.
        val locked = item(id = "L", title = "Secret screening", kind = MediaKind.VIDEO, day = 6, locked = true)
        val open = item(id = "O", title = "Secret picnic", kind = MediaKind.VIDEO, day = 5)
        val both = listOf(locked, open)
        assertEquals(listOf("O"), applyFilters(both, filters(query = "secret")).map { it.id })
        // The type label finds the locked row; the open row's title has no "video" in it.
        assertEquals(
            listOf("L"),
            applyFilters(both, filters(query = "video")).map { it.id },
        )
    }

    @Test
    fun `block height leads the feed order, date breaks ties`() {
        // Locked rows carry no resolved date, so the block is the feed's clock.
        val older = item(id = "a", title = "A", kind = MediaKind.VIDEO, day = 9, block = 100)
        val newer = item(id = "b", title = "B", kind = MediaKind.VIDEO, day = 1, block = 200)
        // Input order and dates both disagree with the blocks; blocks win.
        assertEquals(listOf("b", "a"), applyFilters(listOf(older, newer), filters()).map { it.id })
    }

    @Test
    fun `exact block and date ties break by id, not input order`() {
        // Same block, same date: without a total order the feed's head slot drifted
        // with the DAO's undefined tie order between refreshes.
        val b = item(id = "b", title = "B", kind = MediaKind.VIDEO, day = 5, block = 100)
        val a = item(id = "a", title = "A", kind = MediaKind.VIDEO, day = 5, block = 100)
        assertEquals(listOf("a", "b"), applyFilters(listOf(b, a), filters()).map { it.id })
        assertEquals(listOf("a", "b"), applyFilters(listOf(a, b), filters()).map { it.id })
    }

    @Test
    fun `hidden composes with category and query`() {
        val result = applyFilters(all, filters(hiddenIds = setOf("1"), query = "founding"))
        assertEquals(listOf("3"), result.map { it.id })
    }

    /** `pieceRef` stays null so this fixture needs nothing from the foc composite build. */
    private fun item(
        id: String,
        title: String,
        kind: MediaKind,
        day: Int,
        description: String? = null,
        cache: ContentCacheStatus = ContentCacheStatus.CACHED,
        locked: Boolean = false,
        block: Long? = null,
        favourite: Boolean = false,
        owner: String = "0xabc",
        creatorHandle: String? = null,
    ) = MediaItem(
        id = id,
        kind = kind,
        owner = owner,
        creatorHandle = creatorHandle,
        title = title,
        description = description,
        mimeType = null,
        fileExtension = null,
        filenameHint = null,
        sizeBytes = 1_024,
        createdAt = Instant.parse("2026-01-0${day}T00:00:00Z"),
        createdAtBlock = block,
        expiresAtBlock = null,
        pieceRef = null,
        filecoinCid = null,
        encryptedCid = null,
        cidHash = null,
        gate = null,
        isEncrypted = true,
        encryptionMetadata = null,
        cidEncryptionMetadata = null,
        attestation = null,
        arkivStatus = ArkivStatus.FRESH,
        contentCacheStatus = cache,
        lastAccessedAt = null,
        feedLocked = locked,
        isFavourite = favourite,
    )
}
