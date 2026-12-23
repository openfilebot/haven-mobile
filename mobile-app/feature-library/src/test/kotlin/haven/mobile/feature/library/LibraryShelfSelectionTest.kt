package haven.mobile.feature.library

import cloud.filecoin.foc.cache.FocChain
import cloud.filecoin.foc.cache.PieceRef
import haven.mobile.core.cache.mirror.CachedChapter
import haven.mobile.core.cache.mirror.FavouritesStore
import haven.mobile.core.cache.mirror.FollowStore
import haven.mobile.core.cache.mirror.MediaRepository
import haven.mobile.core.cache.mirror.SeenStore
import haven.mobile.core.cache.mirror.SettingsRepository
import haven.mobile.core.domain.ArkivStatus
import haven.mobile.core.domain.ContentCacheStatus
import haven.mobile.core.domain.GateMetadata
import haven.mobile.core.domain.MediaItem
import haven.mobile.core.domain.MediaKind
import haven.mobile.core.wallet.WalletSession
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.datetime.Instant
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Pins Archive Shelf state transitions: display-mode switching, multi-select rules
 * (locked rows never selectable), select-all toggling, batch confirmation gating,
 * and execution lifecycle.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryShelfSelectionTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private lateinit var collectScope: CoroutineScope
    private lateinit var displayModeFlow: MutableStateFlow<String>
    private lateinit var walletAddressFlow: MutableStateFlow<String?>
    private lateinit var hiddenSetFlow: MutableStateFlow<Set<String>>
    private lateinit var hiddenStore: HiddenItemsStore
    private lateinit var engine: OfflinePackEngine
    private lateinit var viewModel: LibraryViewModel

    private val unlockedA = sampleItem("a", locked = false, epoch = 1L)
    private val unlockedB = sampleItem("b", locked = false, epoch = 1L)
    private val lockedC = sampleItem("c", locked = true, epoch = 2L)

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        displayModeFlow = MutableStateFlow("feed")
        walletAddressFlow = MutableStateFlow("0xabc")
        hiddenSetFlow = MutableStateFlow(emptySet())

        val repository = object : MediaRepository {
            private val items = MutableStateFlow(listOf(unlockedA, unlockedB, lockedC))
            override fun observeAccessible(): Flow<List<MediaItem>> = items
            override fun observeFeed(): Flow<List<MediaItem>> = items
            override suspend fun refreshAccessible(): Result<Unit> = Result.success(Unit)
            override fun observeLibrary(owner: String): Flow<List<MediaItem>> = items
            override suspend fun refreshLibrary(owner: String): Result<Unit> = Result.success(Unit)
            override fun observeItem(id: String): Flow<MediaItem?> = flowOf(null)
            override suspend fun refreshItem(id: String): Result<Unit> = Result.success(Unit)
            override suspend fun noteAccessed(id: String) = Unit
            override suspend fun clearFor(walletAddress: String) = Unit
            override suspend fun cachedChapters(item: MediaItem, fileSizeBytes: Long): List<CachedChapter>? = null
            override suspend fun cacheChapters(item: MediaItem, fileSizeBytes: Long, chapters: List<CachedChapter>) = Unit
        }

        val wallet = mockk<WalletSession> {
            every { address } returns walletAddressFlow
            every { isRestored } returns MutableStateFlow(true)
            every { activeIdentity } returns MutableStateFlow(null)
            every { deviceBackupConfirmed } returns MutableStateFlow(true)
        }
        hiddenStore = mockk(relaxed = true) {
            every { hiddenIds } returns hiddenSetFlow
            coEvery { setHidden(any(), any()) } answers {
                val id = firstArg<String>()
                val hide = secondArg<Boolean>()
                hiddenSetFlow.value = if (hide) hiddenSetFlow.value + id else hiddenSetFlow.value - id
            }
        }
        val favourites = mockk<FavouritesStore> { every { favouriteIds } returns flowOf(emptySet()) }
        val follow = mockk<FollowStore> { every { followedOwners } returns flowOf(emptySet()) }
        val seen = mockk<SeenStore> { every { seenIds } returns flowOf(emptySet()) }
        val settings = mockk<SettingsRepository>(relaxed = true) {
            every { onlyHeldInFeed } returns flowOf(false)
            every { hideSeenInFeed } returns flowOf(false)
            every { feedMediaKinds } returns flowOf(MediaKind.entries.toSet())
            every { enabledChains } returns MutableStateFlow(emptySet())
            every { libraryDisplayMode } returns displayModeFlow
            coEvery { setLibraryDisplayMode(any()) } answers {
                displayModeFlow.value = firstArg()
            }
        }
        engine = mockk(relaxed = true) {
            coEvery { resolveKeyReadyIds(any()) } returns emptySet()
            coEvery { resolvePlayableOnDiskIds(any()) } returns emptySet()
        }

        viewModel = LibraryViewModel(
            mediaRepository = repository,
            walletSession = wallet,
            hiddenItems = hiddenStore,
            favouritesStore = favourites,
            followStore = follow,
            blockedOwnersStore = mockk<haven.mobile.core.cache.mirror.BlockedOwnersStore> { every { blockedOwners } returns flowOf(emptySet()) },
            seenStore = seen,
            settingsRepository = settings,
            offlinePackEngine = engine,
        )

        collectScope = CoroutineScope(mainDispatcher)
        collectScope.launch { viewModel.uiState.collect {} }
        collectScope.launch { viewModel.displayMode.collect {} }
    }

    @AfterEach
    fun tearDown() {
        collectScope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun `openShelf enters Grid and toggleShelfLayout alternates Grid and List`() {
        assertEquals(LibraryDisplayMode.FEED, viewModel.displayMode.value)

        viewModel.openShelf()
        assertEquals(LibraryDisplayMode.GRID, viewModel.displayMode.value)

        viewModel.toggleShelfLayout()
        assertEquals(LibraryDisplayMode.LIST, viewModel.displayMode.value)

        viewModel.toggleShelfLayout()
        assertEquals(LibraryDisplayMode.GRID, viewModel.displayMode.value)
    }

    @Test
    fun `locked items cannot be selected individually or by selectAll`() {
        viewModel.enterSelection("c") // locked
        assertTrue(viewModel.selecting.value)
        assertTrue(viewModel.selectedIds.value.isEmpty())

        viewModel.toggleSelected("c")
        assertTrue(viewModel.selectedIds.value.isEmpty())

        viewModel.toggleSelectAllVisible()
        assertEquals(setOf("a", "b"), viewModel.selectedIds.value)

        // Second tap on selectAll clears the visible unlocked items.
        viewModel.toggleSelectAllVisible()
        assertTrue(viewModel.selectedIds.value.isEmpty())
    }

    @Test
    fun `returning to Feed mode clears selection`() {
        viewModel.openShelf()
        viewModel.enterSelection("a")
        assertEquals(setOf("a"), viewModel.selectedIds.value)

        viewModel.setDisplayMode(LibraryDisplayMode.FEED)
        assertFalse(viewModel.selecting.value)
        assertTrue(viewModel.selectedIds.value.isEmpty())
    }

    @Test
    fun `wallet switch clears active selection`() {
        viewModel.enterSelection("a")
        assertEquals(setOf("a"), viewModel.selectedIds.value)

        walletAddressFlow.value = "0xdef"
        assertFalse(viewModel.selecting.value)
        assertTrue(viewModel.selectedIds.value.isEmpty())
    }

    @Test
    fun `requestOfflinePack publishes Confirming with 1 signature for shared epoch, then executes on confirm`() {
        coEvery { engine.execute(any(), any()) } returns BatchPackState.Finished(
            intent = OfflinePackIntent.STAGE_OFFLINE,
            succeeded = 2,
            failed = 0,
        )

        viewModel.toggleSelectAllVisible()
        viewModel.requestOfflinePack(OfflinePackIntent.STAGE_OFFLINE)

        val confirming = viewModel.batchPackState.value as BatchPackState.Confirming
        assertEquals(1, confirming.plan.signatureCount)
        assertEquals(2, confirming.plan.items.size)

        viewModel.confirmOfflinePack()
        assertFalse(viewModel.selecting.value)
        val finished = viewModel.batchPackState.value as BatchPackState.Finished
        assertEquals(2, finished.succeeded)
        assertEquals(0, finished.failed)
        coVerify(exactly = 1) { engine.execute(any(), any()) }
    }

    @Test
    fun `hideSelected hides checked items and exits selection`() {
        viewModel.enterSelection("a")
        viewModel.hideSelected()

        assertFalse(viewModel.selecting.value)
        assertTrue(viewModel.selectedIds.value.isEmpty())
        assertTrue("a" in hiddenSetFlow.value)
    }

    private companion object {
        fun sampleItem(id: String, locked: Boolean, epoch: Long) = MediaItem(
            id = id,
            kind = MediaKind.VIDEO,
            owner = "0xabc",
            title = "Item $id",
            description = null,
            mimeType = "video/mp4",
            fileExtension = ".mp4",
            filenameHint = null,
            sizeBytes = 4_096L,
            createdAt = Instant.parse("2026-01-01T00:00:00Z"),
            createdAtBlock = 100L,
            expiresAtBlock = null,
            pieceRef = PieceRef(
                pieceCid = "bafk-$id",
                size = 4_096L,
                providerServiceUrls = emptyList(),
                chain = FocChain.CALIBRATION,
            ),
            filecoinCid = null,
            encryptedCid = null,
            cidHash = null,
            gate = null,
            isEncrypted = true,
            encryptionMetadata = GateMetadata.Sealed(
                version = 3,
                encryptedAesKey = "enc-$id",
                cid = "cid-$id",
                chain = "EthSepolia",
                tokenAddress = "0xToken",
                threshold = "1",
                epoch = epoch,
            ),
            cidEncryptionMetadata = null,
            attestation = null,
            arkivStatus = ArkivStatus.FRESH,
            contentCacheStatus = ContentCacheStatus.UNCACHED,
            lastAccessedAt = null,
            feedLocked = locked,
        )
    }
}
