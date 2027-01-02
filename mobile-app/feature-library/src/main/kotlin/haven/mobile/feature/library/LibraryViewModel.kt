package haven.mobile.feature.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import haven.mobile.core.domain.HavenChain
import haven.mobile.core.cache.mirror.FavouritesStore
import haven.mobile.core.cache.mirror.BlockedOwnersStore
import haven.mobile.core.cache.mirror.FollowStore
import haven.mobile.core.cache.mirror.SeenStore
import haven.mobile.core.cache.mirror.MediaRepository
import haven.mobile.core.cache.mirror.SettingsRepository
import haven.mobile.core.domain.ContentCacheStatus
import haven.mobile.core.domain.LocalUnlock
import kotlinx.coroutines.isActive
import haven.mobile.core.domain.MediaItem
import haven.mobile.core.domain.MediaKind
import haven.mobile.core.domain.WatchUnavailableNotice
import haven.mobile.core.wallet.WalletSession
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** How Library presents the catalogue: full-screen vertical feed, 2-column grid, or dense rows. */
enum class LibraryDisplayMode(val raw: String) {
    FEED("feed"),
    GRID("grid"),
    LIST("list"),
    ;

    companion object {
        fun fromRaw(raw: String?): LibraryDisplayMode = when (raw?.trim()?.lowercase()) {
            "grid" -> GRID
            "list" -> LIST
            else -> FEED
        }
    }
}

/** Which kinds the grid is showing. `ALL` is a filter, not a special case. */
enum class LibraryCategory(val label: String, val kind: MediaKind?) {
    ALL("All", null),
    VIDEO("Video", MediaKind.VIDEO),
    AUDIO("Audio", MediaKind.AUDIO),
    IMAGE("Image", MediaKind.IMAGE),
    DOCUMENT("Docs", MediaKind.DOCUMENT),
    FILE("Files", MediaKind.FILE),
}

/**
 * Everything the screen draws, in one object.
 *
 * Previously `filteredItems`, `categoryCounts` and `selectedCategory` were plain getters reading
 * `MutableStateFlow.value`, and `selectCategory` "notified" by re-emitting the same state
 * instance — which `StateFlow` drops as a duplicate. Compose therefore never recomposed and the
 * category chips did nothing. Derived values belong in the emitted state, not beside it.
 */
sealed interface LibraryUiState {
    data object Loading : LibraryUiState
    data object Disconnected : LibraryUiState

    data class Ready(
        /** Already filtered by query + category + residency, sorted newest first. */
        val items: List<MediaItem>,
        /** Everything accessible, before filters — the denominator for "3 of 27". */
        val totalCount: Int,
        /** How many of those will play with no signal. */
        val offlineCount: Int,
        val counts: Map<LibraryCategory, Int>,
        val query: String,
        val category: LibraryCategory,
        val offlineOnly: Boolean,
        /** Favourites-only filter: hearted items (local hearts, see [Filters.favouritesOnly]). */
        val favouritesOnly: Boolean,
        /** How many mirrored items carry a heart — the Favourites chip's count. */
        val favouriteCount: Int,
        /** Following-only filter: items from followed publishers (local follows). */
        val followingOnly: Boolean = false,
        /** How many mirrored items are from followed publishers — the Following chip's count. */
        val followingCount: Int = 0,
        /** Holdings-only switch is on: locked rows are hidden, counts follow what is shown. */
        val onlyHeld: Boolean,
        /** Media kinds shown (Settings); restricted sets hide other kinds entirely. */
        val feedMediaKinds: Set<MediaKind>,
        /** True only for a refresh the user asked for (pull / refresh button). */
        val isRefreshing: Boolean,
        /** True while a silent background sync checks Arkiv. Never drives a spinner. */
        val isSyncing: Boolean = false,
        /** Non-fatal: the mirror still has content, but the last refresh failed. */
        val refreshError: String? = null,
        /** Hidden items in this mirror (shown only while [showHidden]). */
        val hiddenCount: Int,
        val showHidden: Boolean,
        /** Ids hidden via the long-press menu — drives Hide vs Unhide per row. */
        val hiddenIds: Set<String>,
        val blockedOwners: Set<String> = emptySet(),
        /** Hide-seen switch is on (Settings): opened-and-unhearted rows leave the feed. */
        val hideSeen: Boolean = false,
    ) : LibraryUiState

    data class Error(val message: String) : LibraryUiState
}

/**
 * The mirror's own loading tri-state. It replaces the old nullable list, where null
 * carried two meanings at once — "address/feed not resolved yet" and "no wallet" —
 * and the UI read the first as the second, flashing "connect a wallet" over a
 * connected wallet on every cold start and tab re-entry.
 */
internal sealed interface MirrorState {
    data object Loading : MirrorState
    data object Disconnected : MirrorState
    data class Ready(val items: List<MediaItem>) : MirrorState
}

internal data class Filters(
    val query: String,
    val category: LibraryCategory,
    val offlineOnly: Boolean = false,
    /** Narrows to hearted items. Hearts are local bookmarks stamped onto items before filtering. */
    val favouritesOnly: Boolean = false,
    /** Holdings-only feed (Settings): locked rows leave the list entirely. */
    val onlyHeld: Boolean = false,
    /** Media kinds the feed shows (Settings); every kind by default. */
    val allowedKinds: Set<MediaKind> = MediaKind.entries.toSet(),
    val hiddenIds: Set<String> = emptySet(),
    val showHidden: Boolean = false,
    /** Ids this wallet already opened; with [hideSeen], unhearted ones leave the feed. */
    val seenIds: Set<String> = emptySet(),
    /** Hide-seen (Settings): opened-and-unhearted rows leave the list entirely. */
    val hideSeen: Boolean = false,
    /** Following-only filter: narrowed to followed publishers' items. */
    val followingOnly: Boolean = false,
    /** Lowercased publisher addresses this wallet follows (local bookmarks). */
    val followedOwners: Set<String> = emptySet(),
    /** Lowercased publisher addresses blocked from the details sheet; their items leave the feed. */
    val blockedOwners: Set<String> = emptySet(),
)

// @Inject lives on the primary constructor (which keeps its test-friendly
// default for the pack engine): a secondary @Inject constructor over the same
// parameters is a platform declaration clash — nullable params erase identically.
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val mediaRepository: MediaRepository,
    /** Exposed so the trade sheet can execute swaps through the connected wallet. */
    val walletSession: WalletSession,
    private val hiddenItems: HiddenItemsStore,
    private val favouritesStore: FavouritesStore,
    private val followStore: FollowStore,
    private val blockedOwnersStore: BlockedOwnersStore,
    private val seenStore: SeenStore,
    private val settingsRepository: SettingsRepository,
    private val offlinePackEngine: OfflinePackEngine? = null,
) : ViewModel() {

    private val query = MutableStateFlow("")
    private val category = MutableStateFlow(LibraryCategory.ALL)
    private val offlineOnly = MutableStateFlow(false)
    private val favouritesOnly = MutableStateFlow(false)
    private val followingOnly = MutableStateFlow(false)
    private val refreshing = MutableStateFlow(false)
    private val syncing = MutableStateFlow(false)
    private val refreshError = MutableStateFlow<String?>(null)
    private val fatalError = MutableStateFlow<String?>(null)
    private val _unavailableNotice = MutableStateFlow<WatchUnavailableNotice?>(null)
    private val showHidden = MutableStateFlow(false)

    /** Ids the reader hid via the long-press menu; persisted in DataStore. */
    private val hiddenIds: StateFlow<Set<String>> = hiddenItems.hiddenIds
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptySet())

    /** Ids the reader hearted on this device; stamped onto items before filtering. */
    private val favouriteIds: StateFlow<Set<String>> = favouritesStore.favouriteIds
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptySet())

    /** Publisher addresses the reader follows on this device (local bookmarks). */
    private val followedOwners: StateFlow<Set<String>> = followStore.followedOwners
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptySet())

    /** Publisher addresses blocked from the details sheet; their items never reach the feed. */
    private val blockedOwners: StateFlow<Set<String>> = blockedOwnersStore.blockedOwners
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptySet())

    /** Holdings-only feed switch (Settings); when on, locked rows never reach the screen. */
    private val onlyHeldInFeed: StateFlow<Boolean> = settingsRepository.onlyHeldInFeed
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), false)

    /** Ids this wallet opened on this device; drives the hide-seen feed filter. */
    private val seenIds: StateFlow<Set<String>> = seenStore.seenIds
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptySet())

    /** Hide-seen feed switch (Settings); off by default. */
    private val hideSeenInFeed: StateFlow<Boolean> = settingsRepository.hideSeenInFeed
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), false)

    /** True when the active identity is this device's own (empty, silent-signing) key. */
    val isDeviceIdentity: StateFlow<Boolean> = walletSession.activeIdentity
        .map { it?.connector == haven.mobile.core.wallet.WalletSessionImpl.DEVICE_CONNECTOR }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), false)

    /** False until the device wallet's recovery phrase is backed up. */
    val deviceBackupConfirmed: StateFlow<Boolean> = walletSession.deviceBackupConfirmed

    /** Trade/deposit chain set: the reader's explicit Settings pick, or empty (Arbitrum default). */
    val enabledChains: StateFlow<Set<HavenChain>> = settingsRepository.tradeEnabledChains
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptySet())

    /** Media kinds the feed shows (Settings); every kind by default. */
    private val feedMediaKinds: StateFlow<Set<MediaKind>> = settingsRepository.feedMediaKinds
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            MediaKind.entries.toSet(),
        )

    /**
     * Connected wallet, for provenance language (`My contribution` vs `The pool`).
     * See `LibraryLabels`: "mine" is an on-chain comparison, not a text handle.
     */
    val walletAddress: StateFlow<String?> = walletSession.address

    /** Transient notice for a row automatically suppressed after a failed open. */
    val unavailableNotice: StateFlow<WatchUnavailableNotice?> = _unavailableNotice

    /** Persisted view mode (full-screen feed vs grid/list Archive Shelf). */
    val displayMode: StateFlow<LibraryDisplayMode> = settingsRepository.libraryDisplayMode
        .map { LibraryDisplayMode.fromRaw(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), LibraryDisplayMode.FEED)

    private val _selecting = MutableStateFlow(false)
    /** True while multi-select checkboxes and the Offline Pack bar are active in the shelf. */
    val selecting: StateFlow<Boolean> = _selecting.asStateFlow()

    private val _selectedIds = MutableStateFlow<Set<String>>(emptySet())
    /** Checked item ids in the Archive Shelf (unlocked rows only; locked rows cannot be checked). */
    val selectedIds: StateFlow<Set<String>> = _selectedIds.asStateFlow()

    private var readinessJob: Job? = null
    private val _localUnlocks = MutableStateFlow<Map<String, LocalUnlock>>(emptyMap())
    val localUnlocks = _localUnlocks.asStateFlow()

    private val _batchPackState = MutableStateFlow<BatchPackState>(BatchPackState.Idle)
    /** Confirmation, live progress, and terminal report for a batch unlock / offline pack run. */
    val batchPackState: StateFlow<BatchPackState> = _batchPackState.asStateFlow()

    private var batchPackJob: Job? = null

    /**
     * Everything this wallet can read.
     *
     * You join a community and that is how you read, so the library is the union of every archive the
     * wallet has access to — not a list of its own uploads, and not only what happens to be
     * downloaded. Parity with `haven-dapp`, which shows Arkiv's answer merged with the cache
     * (including entities that have since expired on Arkiv) and reports residency per item with a
     * badge rather than by hiding rows.
     *
     * The "Offline" filter narrows it to what plays with no signal, for the times that is the actual
     * question — a filter the reader chooses, not a rule the app imposes.
     */
    private val mirror: StateFlow<MirrorState> =
        combine(walletSession.address, walletSession.isRestored) { address, restored ->
            address to restored
        }.flatMapLatest { (address, restored) ->
            when {
                // Session restore still running: a null address here is unknown,
                // not disconnected — the skeleton (Loading) is the honest state.
                !restored -> flowOf(MirrorState.Loading)
                address == null -> flowOf(MirrorState.Disconnected)
                else -> mediaRepository.observeFeed()
                    .catch { throwable ->
                        // Local mirror read failed: never the raw cause (paths/SQLite text).
                        fatalError.value =
                            "Couldn't read your saved library. Restart OpenFileBot - if this keeps happening, reconnect your wallet."
                        emit(emptyList())
                    }
                    .map { MirrorState.Ready(it) }
            }
        }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), MirrorState.Loading)

    private val filters: StateFlow<Filters> =
        combine(
            query, category, offlineOnly, showHidden, hiddenIds, favouritesOnly,
            onlyHeldInFeed, feedMediaKinds, seenIds, hideSeenInFeed,
            followingOnly, followedOwners, blockedOwners,
        ) { args ->
            @Suppress("UNCHECKED_CAST")
            Filters(
                query = args[0] as String,
                category = args[1] as LibraryCategory,
                offlineOnly = args[2] as Boolean,
                showHidden = args[3] as Boolean,
                hiddenIds = args[4] as Set<String>,
                favouritesOnly = args[5] as Boolean,
                onlyHeld = args[6] as Boolean,
                allowedKinds = args[7] as Set<MediaKind>,
                seenIds = args[8] as Set<String>,
                hideSeen = args[9] as Boolean,
                followingOnly = args[10] as Boolean,
                followedOwners = args[11] as Set<String>,
                blockedOwners = args[12] as Set<String>,
            )
        }.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            Filters("", LibraryCategory.ALL),
        )

    val uiState: StateFlow<LibraryUiState> =
        combine(
            mirror,
            filters,
            refreshing,
            syncing,
            refreshError,
            fatalError,
            favouriteIds,
            onlyHeldInFeed,
            feedMediaKinds,
        ) { args ->
            @Suppress("UNCHECKED_CAST")
            val mirrorState = args[0] as MirrorState
            val f = args[1] as Filters
            val isRefreshing = args[2] as Boolean
            val isSyncing = args[3] as Boolean
            val softError = args[4] as String?
            val hardError = args[5] as String?
            val favourites = args[6] as Set<String>
            val onlyHeld = args[7] as Boolean
            val allowedKinds = args[8] as Set<MediaKind>
            // Hearts are local state: stamp them here so filters, chips and cards all
            // read one stamped list. Locked rows carry the flag too — a hearted item
            // whose gate later slips still belongs in Favourites, as a locked card.
            val items = (mirrorState as? MirrorState.Ready)?.items
                ?.map { it.copy(isFavourite = it.id in favourites) }
                ?: emptyList()
            // Chip counts follow what the feed can show, hide-seen included: a seen,
            // unhearted row is out of the denominator just like a locked one under
            // holdings-only, so no chip promises items the list then hides.
            val counted: List<MediaItem> = items.filter {
                it.owner.trim().lowercase() !in f.blockedOwners &&
                    it.kind in allowedKinds && (!onlyHeld || !it.feedLocked) &&
                    (!f.hideSeen || it.isFavourite || it.id !in f.seenIds)
            }
            when {
                hardError != null -> LibraryUiState.Error(hardError)
                mirrorState is MirrorState.Loading -> LibraryUiState.Loading
                mirrorState is MirrorState.Disconnected -> LibraryUiState.Disconnected
                else -> LibraryUiState.Ready(
                    items = applyFilters(items, f),
                    totalCount = items.size,
                    // Chip counts describe what the feed can show: with holdings-only on,
                    // locked rows are out of the denominator too, so a chip never promises
                    // items the filter then hides. totalCount stays the full catalogue.
                    offlineCount = counted.count { it.isOnDevice() },
                    favouritesOnly = f.favouritesOnly,
                    favouriteCount = counted.count { it.isFavourite },
                    followingOnly = f.followingOnly,
                    followingCount = counted.count { it.owner.lowercase() in f.followedOwners },
                    onlyHeld = onlyHeld,
                    feedMediaKinds = allowedKinds,
                    counts = countByCategory(counted),
                    query = f.query,
                    category = f.category,
                    offlineOnly = f.offlineOnly,
                    isRefreshing = isRefreshing,
                    isSyncing = isSyncing,
                    refreshError = softError,
                    hiddenCount = counted.count { it.id in f.hiddenIds },
                    showHidden = f.showHidden,
                    hiddenIds = f.hiddenIds,
                    blockedOwners = f.blockedOwners,
                    hideSeen = f.hideSeen,
                )
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), LibraryUiState.Loading)

    init {
        // Stale-while-revalidate: the mirror renders instantly from Room, then the
        // Arkiv page walk updates it in place. Silent — see refresh(userInitiated).
        viewModelScope.launch {
            walletSession.address.collect { address ->
                clearSelection()
                readinessJob?.cancel()
                _localUnlocks.value = emptyMap()
                if (address != null) refresh()
            }
        }
        // Recompute held-key badges whenever the mirrored catalogue updates.
        viewModelScope.launch {
            mirror.collect { state ->
                if (state is MirrorState.Ready) {
                    refreshKeyReadiness(state.items)
                }
            }
        }
    }

    /**
     * Revalidate the Room mirror against Arkiv.
     *
     * Automatic calls (app load, returning to this tab) are silent: the already
     * mirrored list — remote and local items alike — stays on screen untouched,
     * new/removed items land in place via observeAccessible, and no spinner or
     * progress bar announces the check. Only [userInitiated] refreshes (pull,
     * refresh button, retry) set [LibraryUiState.Ready.isRefreshing], which is
     * what the pull indicator keys off — the user asked, so feedback is due.
     * A sync already in flight absorbs repeat calls instead of re-walking Arkiv.
     */
    fun refresh(userInitiated: Boolean = false) {
        if (walletSession.address.value == null) return
        if (syncing.value) return
        syncing.value = true
        if (userInitiated) refreshing.value = true
        viewModelScope.launch {
            refreshError.value = null
            // Resolves the wallet's communities and pages each archive into the mirror.
            val result = mediaRepository.refreshAccessible()
            syncing.value = false
            refreshing.value = false
            result.exceptionOrNull()?.let { throwable ->
                // Soft failure: whatever is already mirrored stays on screen.
                refreshError.value = friendlyRefreshError(throwable)
            }
        }
    }

    /** Turns the holdings-only setting off — the empty feed's escape hatch. */
    fun showEverything() {
        viewModelScope.launch { settingsRepository.setOnlyHeldInFeed(false) }
    }

    /** Restores every media kind in the feed — the other empty-feed escape hatch. */
    fun showAllMediaTypes() {
        viewModelScope.launch { settingsRepository.setFeedMediaKinds(MediaKind.entries.toSet()) }
    }

    /**
     * Turns hide-opened off — the empty feed's third escape hatch. Without it,
     * a reader who has opened everything faces "Clear filters" forever:
     * clearing local filters cannot un-hide seen items, the toggle lives in
     * Settings, and the generic empty copy never mentions it.
     */
    fun showOpenedItems() {
        viewModelScope.launch { settingsRepository.setHideSeenInFeed(false) }
    }

    fun toggleOfflineOnly() {
        offlineOnly.value = !offlineOnly.value
    }

    fun toggleFavouritesOnly() {
        favouritesOnly.value = !favouritesOnly.value
    }

    fun toggleFollowingOnly() {
        followingOnly.value = !followingOnly.value
    }

    /** Heart or un-heart [id] on this device only; the stamped list re-emits from the store. */
    fun toggleFavourite(id: String) {
        val favourite = id !in favouriteIds.value
        viewModelScope.launch { favouritesStore.setFavourite(id, favourite) }
    }

    /** Reset only this screen's filters, never the viewer's saved visibility choices. */
    fun clearLibraryFilters() {
        query.value = ""
        clearLibraryChips()
    }

    /** Broaden the current search without deleting the words the reader typed. */
    fun clearLibraryChips() {
        category.value = LibraryCategory.ALL
        offlineOnly.value = false
        favouritesOnly.value = false
        followingOnly.value = false
    }

    fun setQuery(value: String) {
        query.value = value
    }

    fun selectCategory(value: LibraryCategory) {
        category.value = value
    }

    /**
     * Block a publisher from the details sheet: all of their items leave the
     * feed (persisted per wallet in [BlockedOwnersStore]), and any follow of
     * them is dropped so the Following filter can't resurrect them.
     */
    fun blockOwner(owner: String) {
        val target = owner.trim().lowercase().takeIf { it.isNotEmpty() } ?: return
        viewModelScope.launch {
            blockedOwnersStore.setBlocked(target, true)
            followStore.setFollowed(target, false)
        }
    }

    /** Hide an item the viewer confirmed is unavailable. Uses the same persisted hidden set. */
    fun hideUnavailableItem(id: String) {
        hideItem(id)
    }

    /** Hide from the list (top-bar action on the checked set). Persisted; refresh never resurrects it. */
    fun hideItem(id: String) {
        viewModelScope.launch { hiddenItems.setHidden(id, true) }
    }

    /** Restore a hidden item to the list. */
    fun unhideItem(id: String) {
        viewModelScope.launch { hiddenItems.setHidden(id, false) }
    }

    fun toggleShowHidden() {
        showHidden.value = !showHidden.value
    }

    /** Reveal hidden rows, including an automatically suppressed unavailable item. */
    fun showHiddenItems() {
        showHidden.value = true
    }

    /** Stage the transient notice for an automatically suppressed row. */
    fun showUnavailableNotice(notice: WatchUnavailableNotice) {
        _unavailableNotice.value = notice
    }

    /** Clear the transient notice, whether it timed out or was dismissed. */
    fun dismissUnavailableNotice() {
        _unavailableNotice.value = null
    }

    fun dismissRefreshError() {
        refreshError.value = null
    }

    fun retry() {
        fatalError.value = null
        refresh(userInitiated = true)
    }

    // ── Archive Shelf display modes & multi-select Offline Pack actions ─────────────

    fun setDisplayMode(mode: LibraryDisplayMode) {
        if (mode == LibraryDisplayMode.FEED) {
            clearSelection()
        } else {
            (mirror.value as? MirrorState.Ready)?.items?.let { refreshKeyReadiness(it) }
        }
        viewModelScope.launch { settingsRepository.setLibraryDisplayMode(mode.raw) }
    }

    /** Opens the Archive Shelf in Grid mode (or keeps List if already on List). */
    fun openShelf() {
        val next = if (displayMode.value == LibraryDisplayMode.LIST) {
            LibraryDisplayMode.LIST
        } else {
            LibraryDisplayMode.GRID
        }
        setDisplayMode(next)
    }

    /** Toggles between 2-column Grid and dense List inside the Archive Shelf. */
    fun toggleShelfLayout() {
        val next = if (displayMode.value == LibraryDisplayMode.LIST) {
            LibraryDisplayMode.GRID
        } else {
            LibraryDisplayMode.LIST
        }
        setDisplayMode(next)
    }

    fun enterSelection(initialId: String? = null) {
        _selecting.value = true
        if (initialId != null) {
            val eligible = (uiState.value as? LibraryUiState.Ready)?.items
                ?.firstOrNull { it.id == initialId && !it.feedLocked }
            if (eligible != null) {
                _selectedIds.value = setOf(initialId)
            }
        }
    }

    fun clearSelection() {
        _selecting.value = false
        _selectedIds.value = emptySet()
    }

    fun toggleSelected(id: String) {
        val item = (uiState.value as? LibraryUiState.Ready)?.items?.firstOrNull { it.id == id }
        if (item != null && item.feedLocked) return
        _selecting.value = true
        _selectedIds.update { current ->
            if (id in current) current - id else current + id
        }
    }

    /** Selects all currently visible unlocked items, or clears the selection if all are selected. */
    fun toggleSelectAllVisible() {
        val visibleUnlocked = (uiState.value as? LibraryUiState.Ready)?.items
            ?.filter { !it.feedLocked }
            ?.map { it.id }
            ?.toSet()
            .orEmpty()
        if (visibleUnlocked.isEmpty()) return
        _selecting.value = true
        _selectedIds.update { current ->
            if (visibleUnlocked.all { it in current }) current - visibleUnlocked
            else current + visibleUnlocked
        }
    }

    /** Hides or unhides every checked item in one tap, then exits selection mode. */
    fun hideSelected() {
        val ready = uiState.value as? LibraryUiState.Ready ?: return
        val targetIds = _selectedIds.value
        if (targetIds.isEmpty()) return
        val allCurrentlyHidden = targetIds.all { it in ready.hiddenIds }
        val hide = !allCurrentlyHidden
        clearSelection()
        viewModelScope.launch {
            targetIds.forEach { id -> hiddenItems.setHidden(id, hide) }
        }
    }

    /**
     * Prepares a batch [OfflinePackPlan] for the checked items, computing the exact
     * wallet signature count before showing the confirmation dialog.
     */
    fun requestOfflinePack(intent: OfflinePackIntent) {
        val engine = offlinePackEngine ?: return
        val ready = uiState.value as? LibraryUiState.Ready ?: return
        val checked = ready.items.filter { it.id in _selectedIds.value && !it.feedLocked }
        if (checked.isEmpty()) return
        viewModelScope.launch {
            val keys = engine.resolveKeyReadyIds(checked)
            val onDisk = engine.resolvePlayableOnDiskIds(checked)
            val plan = OfflinePackPlanner.buildPlan(
                intent = intent,
                selectedItems = checked,
                keyReadyIds = keys,
                playableOnDiskIds = onDisk,
            )
            if (plan.isAlreadySatisfied) {
                clearSelection()
                _batchPackState.value = BatchPackState.Finished(
                    intent = intent,
                    succeeded = checked.size,
                    failed = 0,
                )
                (mirror.value as? MirrorState.Ready)?.items?.let { refreshKeyReadiness(it) }
            } else {
                _batchPackState.value = BatchPackState.Confirming(plan)
            }
        }
    }

    /** User approved the signature/download disclosure — execute the plan. */
    fun confirmOfflinePack() {
        val engine = offlinePackEngine ?: return
        val confirming = _batchPackState.value as? BatchPackState.Confirming ?: return
        clearSelection()
        batchPackJob?.cancel()
        batchPackJob = viewModelScope.launch {
            _batchPackState.value = BatchPackState.Running(
                intent = confirming.plan.intent,
                phase = "Starting\u2026",
                completed = 0,
                total = confirming.plan.items.size,
            )
            val outcome = engine.execute(confirming.plan) { progress ->
                _batchPackState.value = progress
            }
            _batchPackState.value = outcome
            (mirror.value as? MirrorState.Ready)?.items?.let { refreshKeyReadiness(it) }
        }
    }

    /** Cancels a pending confirmation or an in-flight batch pack run. */
    fun cancelOfflinePack() {
        batchPackJob?.cancel()
        batchPackJob = null
        _batchPackState.value = BatchPackState.Idle
    }

    fun dismissBatchResult() {
        if (_batchPackState.value is BatchPackState.Finished) {
            _batchPackState.value = BatchPackState.Idle
        }
    }

    private fun refreshKeyReadiness(items: List<MediaItem>) {
        val engine = offlinePackEngine ?: return
        val wallet = walletSession.address.value ?: return
        readinessJob?.cancel()
        readinessJob = viewModelScope.launch {
            val result = runCatching { engine.resolveLocalUnlocks(items) }.getOrDefault(emptyMap())
            if (isActive && wallet == walletSession.address.value) _localUnlocks.value = result
        }
    }

    private companion object {
        /** Keeps the Room subscription alive across a configuration change. */
        const val STOP_TIMEOUT_MS = 5_000L
    }
}

/** The media-type label a locked row may be searched by — the one fact a locked row shows. */
internal fun MediaKind.feedTypeLabel(): String = when (this) {
    MediaKind.VIDEO -> "Video"
    MediaKind.AUDIO -> "Audio"
    MediaKind.IMAGE -> "Image"
    MediaKind.DOCUMENT -> "Document"
    MediaKind.FILE -> "File"
}

/**
 * Pure so it can be tested without Room, a wallet, or a coroutine dispatcher.
 *
 * The feed is sequential, newest first: block height leads (every row has one, locked
 * rows included), resolved creation date breaks ties for rows that carry one.
 *
 * Search is lock-aware: an unlocked row matches on title, description or piece CID; a
 * locked row matches only on its media type. Matching a locked title would leak it one
 * yes/no at a time — the same oracle the redacted card exists to close.
 */
internal fun applyFilters(items: List<MediaItem>, filters: Filters): List<MediaItem> {
    val kind = filters.category.kind
    val terms = filters.query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }.distinct()
    return items.asSequence()
        .filter { kind == null || it.kind == kind }
        // Media kinds shown (Settings): a kind switched off leaves the feed entirely,
        // whatever the chip says. The chip still composes — it narrows within the kinds.
        .filter { it.kind in filters.allowedKinds }
        .filter { !filters.offlineOnly || it.isOnDevice() }
        .filter { !filters.favouritesOnly || it.isFavourite }
        // Following is a local bookmark axis like Favourites: the followed set
        // is publishers (owners), stamped by address — a follow grants no
        // access, it only narrows the feed to those publishers' rows.
        .filter { !filters.followingOnly || it.owner.lowercase() in filters.followedOwners }
        // Blocked publishers (details-sheet Block uploader): all of their items
        // leave the feed, whatever any other filter says.
        .filter { it.owner.trim().lowercase() !in filters.blockedOwners }
        // Hide-seen (Settings): opened and not hearted leaves the feed. A heart keeps
        // the row — hearting is the reader saying "keep this in front of me".
        .filter { !filters.hideSeen || it.isFavourite || it.id !in filters.seenIds }
        // Holdings-only (Settings): the reader asked to see only what the wallet can
        // open, so locked rows leave the list instead of rendering redacted.
        .filter { !filters.onlyHeld || !it.feedLocked }
        .filter { filters.showHidden || it.id !in filters.hiddenIds }
        .filter { item ->
            if (terms.isEmpty()) return@filter true
            if (item.feedLocked) {
                // Only the visible type can contribute a match, even for mixed queries.
                val label = item.kind.feedTypeLabel().lowercase()
                terms.all { label.contains(it) }
            } else {
                val fields = listOfNotNull(
                    item.title, item.description, item.pieceRef?.pieceCid, item.owner, item.creatorHandle,
                ).map { it.lowercase() }
                terms.all { term -> fields.any { it.contains(term) } }
            }
        }
        .sortedWith(
            // Total order: id breaks block+date ties. Without it, tied rows took the
            // DAO's undefined order, and the feed's first slot could drift between
            // refreshes (REPLACE rewrites rowids) even though nothing was shuffled.
            compareByDescending<MediaItem> { it.createdAtBlock ?: Long.MIN_VALUE }
                .thenByDescending { it.createdAt }
                .thenBy { it.id },
        )
        .toList()
}

/**
 * A refresh failure is not a failed screen (the mirror is still valid), and the
 * reader-facing banner must not show raw exception text — endpoints, socket
 * messages and stack-flavoured strings tell the user nothing they can act on.
 * Map the cause chain to a short human sentence + the obvious next step;
 * the raw cause stays in logs/diagnostics, not on the feed.
 */
/**
 * True when hide-opened alone explains an empty list: the setting is on, no
 * search is running, and no other active filter (offline/favourites/following
 * each carry their own empty copy + escape). Favourites are exempt from
 * hide-opened in the filter itself, so favouritesOnly can never land here.
 * Pure so the empty-state branch is unit-tested.
 */
internal fun seenHiddenExplainsEmpty(
    hideSeen: Boolean,
    queryBlank: Boolean,
    offlineOnly: Boolean,
    favouritesOnly: Boolean,
    followingOnly: Boolean,
): Boolean = hideSeen && queryBlank && !offlineOnly && !favouritesOnly && !followingOnly

internal fun friendlyRefreshError(throwable: Throwable): String {
    val haystack = generateSequence(throwable) { it.cause }
        .joinToString(" ") { listOfNotNull(it.javaClass.simpleName, it.message).joinToString(":") }
        .lowercase()
    return when {
        "429" in haystack || "ratelimit" in haystack || "rate limit" in haystack ||
            "too many requests" in haystack || "busy right now" in haystack ->
            "The library index is busy right now. Your saved library is still here \u2014 pull to refresh in a moment."
        "timeout" in haystack || "timed out" in haystack ->
            "Checking timed out. You\u2019re still seeing what\u2019s saved on this device \u2014 pull to refresh when you have a better connection."
        "unknownhost" in haystack || "unable to resolve" in haystack ||
            "connect" in haystack || "socket" in haystack || "network" in haystack ||
            "offline" in haystack || "unreachable" in haystack ->
            "No connection just now. You\u2019re still seeing what\u2019s saved on this device \u2014 pull to refresh when you have signal."
        else ->
            "Couldn\u2019t check for new items just now. What\u2019s already on this device is still here \u2014 pull to refresh to try again."
    }
}

internal fun countByCategory(items: List<MediaItem>): Map<LibraryCategory, Int> =
    LibraryCategory.entries.associateWith { category ->
        val kind = category.kind
        if (kind == null) items.size else items.count { it.kind == kind }
    }

/** Complete local bytes only. A key may still be needed; partial files require more reads. */
internal fun MediaItem.isOnDevice(): Boolean = contentCacheStatus == ContentCacheStatus.CACHED
