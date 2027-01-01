package haven.mobile.feature.watch

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import cloud.filecoin.foc.cache.FblReader
import cloud.filecoin.foc.cache.PieceRef
import dev.ic.kotlin.cbor.CborEncoder
import dev.ic.kotlin.cbor.CborValue
import dev.ic.kotlin.crypto.fee.Fee
import haven.mobile.core.attestation.AttestationVerifier
import haven.mobile.core.cache.FblPieceByteSource
import haven.mobile.core.cache.HavenCache
import haven.mobile.core.cache.PieceByteSource
import haven.mobile.core.cache.PlaintextSpool
import haven.mobile.core.cache.UnlockedStore
import haven.mobile.core.cache.VerifiedCompletionSource
import haven.mobile.core.cache.mirror.FavouritesStore
import haven.mobile.core.cache.mirror.FollowStore
import haven.mobile.core.cache.mirror.MediaRepository
import haven.mobile.core.cache.mirror.SeenStore
import haven.mobile.core.cache.mirror.SettingsRepository
import haven.mobile.core.collections.GateAccessChecker
import haven.mobile.core.crypto.AesKeyCache
import haven.mobile.core.crypto.HavenCipher
import haven.mobile.core.domain.ArkivStatus
import haven.mobile.core.domain.ContentCacheStatus
import haven.mobile.core.domain.MediaItem
import haven.mobile.core.domain.MediaKind
import haven.mobile.core.domain.TokenGate
import haven.mobile.core.haven.aol.HavenAol
import haven.mobile.core.haven.aol.walletPieceKey
import haven.mobile.core.wallet.WalletSession
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.datetime.Instant
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * End-to-end FEE Scheme 2 + multi-leaf FBL verification:
 *  1. FEE range decryption across an FBL tree whose chunk boundaries straddle leaf boundaries
 *     (trailing `moov`-style tail seek, mid-file boundary seek, and full sequential playback).
 *  2. First play (uncached) -> verified completion residency refresh -> second play (locally
 *     cached, offline) opening immediately via range decryption without blocking on Stage 2
 *     or failing offline.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FblFeePlaybackTest {

    @TempDir
    lateinit var tempDir: File

    private val testDispatcher = StandardTestDispatcher()
    private val kek = ByteArray(32) { (it + 0x11).toByte() }
    private val cek = ByteArray(32) { (it + 0x41).toByte() }
    private val plaintext = ByteArray(14_000) { ((it * 13 + 7) % 251).toByte() }

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        FeeStreamRegistry.forgetAll()
        mockkStatic(Uri::class)
        every { Uri.parse(any()) } answers {
            val raw = firstArg<String>()
            val scheme = raw.substringBefore("://", "")
            val path = "/" + raw.substringAfter("://", "").substringAfter('/', "")
            mockk<Uri>(relaxed = true) {
                every { this@mockk.scheme } returns scheme
                every { this@mockk.path } returns path
                every { this@mockk.toString() } returns raw
            }
        }
    }

    @AfterEach
    fun tearDown() {
        FeeStreamRegistry.forgetAll()
        unmockkStatic(Uri::class)
        Dispatchers.resetMain()
    }

    @Test
    fun `multi-part FBL FEE Scheme 2 blob range-decrypts across leaf boundaries and tail seeks`() {
        // The minimum 4096-byte FEE chunks straddle the 3500-byte FBL leaves.
        val feeBlob = buildFeeScheme2Blob(kek = kek, cek = cek, plaintext = plaintext, chunkSize = 4096)
        val fblSource = buildMultiLeafFblSource(feeBlob, leafSize = 3500)

        ProgressiveCarFeeRangeSource(fblSource).use { rangeSource ->
            val env = Fee.readEnvelope(rangeSource)
            assertEquals(plaintext.size.toLong(), env.plaintextLengthLong)
            val unwrappedCek = env.unwrapCek(kek)

            // 1. Seek directly to trailing container index (last 350 bytes, e.g. MP4 moov atom).
            val tailStart = plaintext.size - 350
            val tailBytes = readDecryptedRange(rangeSource, env, unwrappedCek, tailStart.toLong(), 350)
            assertArrayEquals(plaintext.copyOfRange(tailStart, plaintext.size), tailBytes)

            // 2. Seek to a mid-file range spanning FBL leaf & FEE chunk boundaries.
            val midBytes = readDecryptedRange(rangeSource, env, unwrappedCek, 3100L, 2900)
            assertArrayEquals(plaintext.copyOfRange(3100, 6000), midBytes)

            // 3. Full sequential playback in irregular 333-byte reads.
            val ds = FeeDataSource(
                source = rangeSource,
                key = ByteArray(0),
                keyIsKek = false,
                plaintextLength = plaintext.size.toLong(),
                preloadedEnvelope = env,
                preloadedCek = unwrappedCek,
                ownsSource = false,
            )
            assertEquals(plaintext.size.toLong(), ds.begin(0L, C.LENGTH_UNSET.toLong()))
            val out = ByteArrayOutputStream()
            val buf = ByteArray(333)
            while (true) {
                val n = ds.read(buf, 0, buf.size)
                if (n == C.RESULT_END_OF_INPUT) break
                if (n > 0) out.write(buf, 0, n)
            }
            ds.close()
            assertArrayEquals(plaintext, out.toByteArray())
        }
    }

    private fun session(id: String, source: dev.ic.kotlin.crypto.fee.FeeRangeSource = mockk()) =
        StreamingSession(id, "same-piece", source, null, ByteArray(32) { 7 }, 123)

    @Test fun staleHandlesNeverResolveToAnotherSession() {
        val first = session("first")
        val firstUri = FeeStreamRegistry.register(first)
        val second = session("second")
        val secondUri = FeeStreamRegistry.register(second)
        val replacement = session("first")
        val replacementUri = FeeStreamRegistry.register(replacement)
        assertTrue(first.isClosed)
        assertEquals(null, FeeStreamRegistry.sessionFor(firstUri))
        FeeStreamRegistry.forget(firstUri)
        assertEquals(replacement, FeeStreamRegistry.sessionFor(replacementUri))
        assertEquals(second, FeeStreamRegistry.sessionFor(secondUri))
        FeeStreamRegistry.forgetAll()
        assertTrue(second.isClosed && replacement.isClosed)
    }

    @Test fun retiringBorrowedSessionKeepsBytesUntilLastRelease() {
        val source = object : dev.ic.kotlin.crypto.fee.FeeRangeSource, java.io.Closeable {
            var closes = 0
            override fun size() = 1
            override fun readAt(offset: Int, length: Int) = byteArrayOf(1)
            override fun close() {
                closes++
                throw java.io.IOException("synthetic cleanup failure")
            }
        }
        val borrowed = session("borrowed", source)
        borrowed.acquire()
        borrowed.acquire()
        borrowed.close()
        borrowed.release()
        assertEquals(0, source.closes)
        assertEquals(7, borrowed.cek!!.first().toInt())
        org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException::class.java) { borrowed.release() }
        assertEquals(1, source.closes)
        assertArrayEquals(ByteArray(32), borrowed.cek)
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException::class.java) { borrowed.release() }
    }

    @Test fun warmPlaybackUsesLibraryPlaintextWithoutAnotherTransfer() = kotlinx.coroutines.runBlocking {
        val media = fblMediaItem("library-playback")
        val wallet = mockk<WalletSession> { every { address } returns MutableStateFlow<String?>(WALLET_ADDRESS) }
        val player = mockk<cloud.filecoin.foc.cache.FeePlayback> {
            every { length } returns 42L
            coEvery { readAt(17L, 2) } returns byteArrayOf(1, 2)
            every { close() } returns Unit
        }
        val cache = mockk<HavenCache> {
            coEvery { storesUnlocked() } returns false
            coEvery { openAuthenticated(any(), any()) } returns player
        }
        val spool = mockk<PlaintextSpool> { coEvery { find(any(), any()) } returns null }
        val keys = AesKeyCache().apply { put(walletPieceKey(WALLET_ADDRESS, "library-playback"), kek) }
        val manager = FeedPreparationManager(
            mockk(), cache, mockk(), mockk(), spool, haven.mobile.core.cache.SpoolPins(),
            keys, mockk(relaxed = true), wallet,
        )
        try {
            val warm = manager.prepare(media) as FeedPrepared.StreamReady
            val live = requireNotNull(FeeStreamRegistry.sessionFor(warm.uri))
            assertEquals(42L, live.lengthBytes)
            assertTrue(live.cek == null && live.envelope == null)
            assertTrue(live.source.readAt(17L, 2).contentEquals(byteArrayOf(1, 2)))
            coVerify(exactly = 0) { cache.openPlaybackRaw(any()) }
            coVerify(exactly = 0) { cache.openSeekablePiece(any()) }
        } finally {
            manager.forgetAll()
        }
        io.mockk.verify(exactly = 1) { player.close() }
    }

    @Test fun warmEvictionOnlyClosesItsOwnHandleAndRejectsChangedRecords() = kotlinx.coroutines.runBlocking {
        val media = fblMediaItem("same-piece")
        val blob = buildFeeScheme2Blob(kek, cek, plaintext, 4096)
        val walletAddress = MutableStateFlow<String?>(WALLET_ADDRESS)
        val wallet = mockk<WalletSession> { every { address } returns walletAddress }
        val cache = mockk<HavenCache> {
            coEvery { storesUnlocked() } returns false
            coEvery { openAuthenticated(any(), any()) } returns null
            coEvery { openPlaybackRaw(any()) } returns null
            coEvery { openSeekablePiece(any()) } answers { buildMultiLeafFblSource(blob, 3500) }
        }
        val spool = mockk<PlaintextSpool> { coEvery { find(any(), any()) } returns null }
        val pins = haven.mobile.core.cache.SpoolPins()
        val keys = AesKeyCache().apply { put(walletPieceKey(WALLET_ADDRESS, "same-piece"), kek) }
        val manager = FeedPreparationManager(
            mockk(), cache, mockk(), mockk(), spool, pins, keys, mockk(relaxed = true), wallet,
        )
        val active = session(media.id)
        val activeUri = FeeStreamRegistry.register(active)
        val warmed = manager.prepare(media) as FeedPrepared.StreamReady
        val original = requireNotNull(FeeStreamRegistry.sessionFor(warmed.uri))
        assertEquals(active, FeeStreamRegistry.sessionFor(activeUri))
        assertEquals(setOf("same-piece"), pins.snapshot())
        assertEquals(null, manager.preparationFor(fblMediaItem("replacement")))
        assertEquals(null, manager.preparationFor(media.copy(gate = null)))
        FeeStreamRegistry.forget(warmed.uri)
        val retry = manager.prepare(media) as FeedPrepared.StreamReady
        assertTrue(original.isClosed)
        assertNotNull(FeeStreamRegistry.sessionFor(retry.uri))
        manager.retainWindow(emptySet())
        assertTrue(pins.snapshot().isEmpty())
        assertTrue(manager.states.value.isEmpty())
        assertEquals(null, FeeStreamRegistry.sessionFor(retry.uri))
        assertEquals(active, FeeStreamRegistry.sessionFor(activeUri))
        manager.forgetAll()
    }

    @Test fun verifiedEnvelopeWithoutLengthStagesWithoutASeekableProbe() = kotlinx.coroutines.runBlocking {
        val media = fblMediaItem("local-piece")
        val blob = buildFeeScheme2Blob(kek, cek, plaintext, 4096, declareLength = false)
        val reader = mockk<cloud.filecoin.foc.cache.RawContentReader> {
            every { length } returns blob.size.toLong()
            coEvery { readAt(any(), any()) } answers {
                val offset = firstArg<Long>().toInt()
                blob.copyOfRange(offset, offset + secondArg<Int>())
            }
            every { close() } returns Unit
        }
        val cache = mockk<HavenCache> {
            coEvery { storesUnlocked() } returns false
            coEvery { openAuthenticated(any(), any()) } returns null
            coEvery { openPlaybackRaw(any()) } returns reader
        }
        val wallet = mockk<WalletSession> {
            every { address } returns MutableStateFlow<String?>(WALLET_ADDRESS)
        }
        val keys = AesKeyCache().apply { put(walletPieceKey(WALLET_ADDRESS, "local-piece"), kek) }
        val staged = java.io.File.createTempFile("verified", ".bin")
        val cipher = mockk<HavenCipher> {
            every { decryptStream(any(), any(), null) } answers { secondArg() }
        }
        val spool = mockk<PlaintextSpool> {
            coEvery { find(any(), any()) } returns null
            coEvery { write(any(), any(), any()) } coAnswers {
                val chunks = secondArg<kotlinx.coroutines.flow.Flow<ByteArray>>()
                staged.outputStream().use { out -> chunks.collect { out.write(it) } }
                Result.success(staged)
            }
        }
        val manager = FeedPreparationManager(
            mockk(), cache, mockk(), cipher, spool, haven.mobile.core.cache.SpoolPins(),
            keys, mockk(relaxed = true), wallet,
        )
        try {
            assertEquals(FeedPrepared.FileReady(staged), manager.prepare(media))
            assertArrayEquals(blob, staged.readBytes())
            coVerify(exactly = 0) { cache.openSeekablePiece(any()) }
            io.mockk.verify(exactly = 0) { cache.streamLive(any()) }
            io.mockk.verify(exactly = 2) { reader.close() }
        } finally {
            manager.forgetAll()
            staged.delete()
        }
        Unit
    }

    @Test fun failedLocalVerificationStopsBeforeNetworkOrStaging() = runTest(testDispatcher) {
        val cid = "bafkzcibsynthetic"
        val media = fblMediaItem(cid)
        val cache = mockk<HavenCache>(relaxed = true) {
            coEvery { exists(cid) } returns true
            coEvery { openAuthenticated(any(), any()) } throws java.io.IOException("bad device CAR")
        }
        val keys = AesKeyCache().apply { put(walletPieceKey(WALLET_ADDRESS, cid), kek) }
        val repo = mockk<MediaRepository>(relaxed = true) {
            every { observeItem(media.id) } returns flowOf(media)
            every { observeComments(media.id) } returns flowOf(emptyList())
            coEvery { refreshItem(media.id) } returns Result.success(Unit)
        }
        val vm = buildViewModel(media, cache, keys, repo)
        val collector = backgroundScope.launch { vm.uiState.collect {} }
        vm.open(media.id)
        advanceUntilIdle()
        vm.prepare(media)
        val state = awaitStreamingState(vm) { advanceUntilIdle() }
        assertEquals("PLAYBACK_READ_FAILED", (state as? ContentState.Failed)?.code)
        coVerify(exactly = 0) { cache.openPlaybackRaw(any()) }
        coVerify(exactly = 0) { cache.openSeekablePiece(any()) }
        io.mockk.verify(exactly = 0) { cache.streamLive(any()) }
        collector.cancel()
    }

    @Test
    fun `FBL video streams on first play, refreshes residency on completion, and plays locally offline on second play`() =
        runTest(testDispatcher) {
            val feeBlob = buildFeeScheme2Blob(kek = kek, cek = cek, plaintext = plaintext, chunkSize = 4096)
            val manifestCid = "bafkzcibfblmanifest00000000000000000000000000000000000000000000"
            val media = fblMediaItem(manifestCid)

            var allLeavesCached = false
            var completionListener: (() -> Unit)? = null

            fun controllableFblSource(): PieceByteSource {
                val delegate = buildMultiLeafFblSource(feeBlob, leafSize = 3500)
                return object : PieceByteSource by delegate, VerifiedCompletionSource {
                    override val isComplete: Boolean get() = allLeavesCached
                    override fun onVerifiedComplete(listener: () -> Unit): AutoCloseable {
                        if (allLeavesCached) {
                            listener()
                        } else {
                            completionListener = listener
                        }
                        return AutoCloseable { if (completionListener === listener) completionListener = null }
                    }
                }
            }

            val havenCache = mockk<HavenCache>(relaxed = true) {
                coEvery { storesUnlocked() } returns true
                coEvery { exists(manifestCid) } answers { allLeavesCached }
                coEvery { cacheStatus(manifestCid) } answers {
                    if (allLeavesCached) ContentCacheStatus.CACHED else ContentCacheStatus.UNCACHED
                }
                coEvery { isAvailable(any()) } answers {
                    if (allLeavesCached) error("offline second play must not probe remote providers")
                    true
                }
                coEvery { openAuthenticated(any(), any()) } returns null
                coEvery { openPlaybackRaw(any()) } returns null
                coEvery { openSeekablePiece(any()) } answers { controllableFblSource() }
                every { streamLive(any()) } answers {
                    error("FBL second play must range-decrypt directly instead of running Stage 2 streamLive")
                }
            }

            val aesKeyCache = AesKeyCache().apply {
                put(walletPieceKey(WALLET_ADDRESS, manifestCid), kek)
            }
            val mediaRepository = mockk<MediaRepository>(relaxed = true) {
                every { observeItem(media.id) } returns flowOf(media)
                every { observeComments(media.id) } returns flowOf(emptyList())
                coEvery { refreshItem(media.id) } returns Result.success(Unit)
            }

            // ── Play #1: uncached FBL video streams and notifies residency on leaf completion ──
            val vm1 = buildViewModel(media, havenCache, aesKeyCache, mediaRepository)
            val collector1 = backgroundScope.launch { vm1.uiState.collect {} }
            vm1.open(media.id)
            advanceUntilIdle()
            vm1.prepare(media)
            val firstContent = awaitStreamingState(vm1) { advanceUntilIdle() }

            assertTrue(firstContent is ContentState.Streaming, "Expected Streaming on first play, got $firstContent")
            val firstSession = FeeStreamRegistry.sessionFor((firstContent as ContentState.Streaming).uri)
            assertNotNull(firstSession)
            assertArrayEquals(
                plaintext,
                readDecryptedRange(firstSession!!.source, firstSession.envelope!!, firstSession.cek!!, 0L, plaintext.size),
            )

            // All leaves finish downloading and verifying during Play #1.
            allLeavesCached = true
            completionListener?.invoke()
            advanceUntilIdle()
            coVerify(atLeast = 1) { mediaRepository.noteAccessed(media.id) }
            collector1.cancel()
            FeeStreamRegistry.forgetAll()

            // ── Play #2 ("the next time"): all leaves cached locally, device offline, no PlaintextSpool/UnlockedStore file ──
            val vm2 = buildViewModel(media, havenCache, aesKeyCache, mediaRepository)
            val collector2 = backgroundScope.launch { vm2.uiState.collect {} }
            vm2.open(media.id)
            advanceUntilIdle()
            vm2.prepare(media)
            val secondContent = awaitStreamingState(vm2) { advanceUntilIdle() }

            assertTrue(
                secondContent is ContentState.Streaming,
                "Expected instant local Streaming on second play when FBL leaves are cached, got $secondContent",
            )
            val secondSession = FeeStreamRegistry.sessionFor((secondContent as ContentState.Streaming).uri)
            assertNotNull(secondSession)
            assertArrayEquals(
                plaintext,
                readDecryptedRange(secondSession!!.source, secondSession.envelope!!, secondSession.cek!!, 0L, plaintext.size),
            )
            collector2.cancel()
        }

    // ── Test helpers ──────────────────────────────────────────────────────────────────────────

    /**
     * `tryFeeStream` hops onto real `Dispatchers.IO` before resuming on `testDispatcher`,
     * so pump `advanceUntilIdle` alongside brief sleeps until the background IO hop settles.
     */
    private fun awaitStreamingState(vm: WatchViewModel, pumpMain: () -> Unit): ContentState? {
        repeat(100) {
            pumpMain()
            val current = (vm.uiState.value as? WatchUiState.Ready)?.content
            if (current is ContentState.Streaming || current is ContentState.Failed) {
                return current
            }
            Thread.sleep(20)
        }
        pumpMain()
        return (vm.uiState.value as? WatchUiState.Ready)?.content
    }

    private fun readDecryptedRange(
        source: dev.ic.kotlin.crypto.fee.FeeRangeSource,
        env: dev.ic.kotlin.crypto.fee.FeeEnvelope,
        unwrappedCek: ByteArray,
        startOffset: Long,
        length: Int,
    ): ByteArray {
        val ds = FeeDataSource(
            source = source,
            key = ByteArray(0),
            keyIsKek = false,
            plaintextLength = plaintext.size.toLong(),
            preloadedEnvelope = env,
            preloadedCek = unwrappedCek,
            ownsSource = false,
        )
        assertEquals(length.toLong(), ds.begin(startOffset, length.toLong()))
        val out = ByteArray(length)
        var readTotal = 0
        while (readTotal < length) {
            val n = ds.read(out, readTotal, length - readTotal)
            if (n <= 0) break
            readTotal += n
        }
        ds.close()
        assertEquals(length, readTotal)
        return out
    }

    private fun buildMultiLeafFblSource(data: ByteArray, leafSize: Int): FblPieceByteSource {
        fun sha256(bytes: ByteArray): ByteArray =
            MessageDigest.getInstance("SHA-256").digest(bytes)
        fun rawCid(bytes: ByteArray): ByteArray =
            byteArrayOf(0x01, 0x55, 0x12, 0x20) + sha256(bytes)
        fun ByteArray.hex(): String =
            joinToString("") { "%02x".format(it.toInt() and 0xFF) }

        val blocks = HashMap<String, ByteArray>()
        val entries = ArrayList<CborValue>()
        var pos = 0
        while (pos < data.size) {
            val end = minOf(pos + leafSize, data.size)
            val slice = data.copyOfRange(pos, end)
            val cid = rawCid(slice)
            blocks[cid.hex()] = slice
            entries += CborValue.CborArray(
                listOf(
                    CborValue.CborUnsigned(slice.size.toLong()),
                    CborValue.CborTag(42L, CborValue.CborByteString(byteArrayOf(0x00) + cid)),
                ),
            )
            pos = end
        }
        val rootBlock = CborEncoder.encode(CborValue.CborArray(entries))
        val rootCid = byteArrayOf(0x01, 0x71, 0x12, 0x20) + sha256(rootBlock)
        blocks[rootCid.hex()] = rootBlock

        val reader = FblReader(rootCid) { cid ->
            blocks[cid.hex()] ?: error("missing block ${cid.hex()}")
        }
        return FblPieceByteSource(reader)
    }

    private fun buildViewModel(
        media: MediaItem,
        havenCache: HavenCache,
        aesKeyCache: AesKeyCache,
        mediaRepository: MediaRepository,
    ): WatchViewModel {
        val havenAol = mockk<HavenAol>(relaxed = true) {
            coEvery { precheck(any()) } returns null
            coEvery { hasCachedKey(any()) } returns true
        }
        val unlockedStore = mockk<UnlockedStore>(relaxed = true) {
            coEvery { find(any()) } returns null
            coEvery { exists(any()) } returns false
        }
        val plaintextSpool = mockk<PlaintextSpool>(relaxed = true) {
            coEvery { find(any(), any()) } returns null
        }
        val favouritesStore = mockk<FavouritesStore>(relaxed = true) {
            every { favouriteIds } returns MutableStateFlow(emptySet())
        }
        val followStore = mockk<FollowStore>(relaxed = true) {
            every { followedOwners } returns MutableStateFlow(emptySet())
        }
        val settingsRepository = mockk<SettingsRepository>(relaxed = true) {
            every { enabledChains } returns MutableStateFlow(emptySet())
            every { tradeEnabledChains } returns MutableStateFlow(emptySet())
            every { playbackSpeed } returns flowOf(1f)
        }
        val feedPreparationManager = mockk<FeedPreparationManager>(relaxed = true) {
            every { preparationFor(any()) } returns null
        }
        val walletSession = mockk<WalletSession>(relaxed = true) {
            every { address } returns MutableStateFlow(WALLET_ADDRESS)
            every { isLive } returns MutableStateFlow(true)
            every { activeIdentity } returns MutableStateFlow(null)
        }
        val playbackSession = PlaybackSession()
        val appContext = mockk<Context>(relaxed = true) {
            every { cacheDir } returns tempDir
            every { filesDir } returns tempDir
            every { noBackupFilesDir } returns tempDir
        }
        return WatchViewModel(
            havenAol = havenAol,
            havenCache = havenCache,
            unlockedStore = unlockedStore,
            havenCipher = mockk<HavenCipher>(relaxed = true),
            plaintextSpool = plaintextSpool,
            aesKeyCache = aesKeyCache,
            mediaRepository = mediaRepository,
            favouritesStore = favouritesStore,
            followStore = followStore,
            attestationVerifier = mockk<AttestationVerifier>(relaxed = true),
            seenStore = mockk<SeenStore>(relaxed = true),
            gateAccessChecker = mockk<GateAccessChecker>(relaxed = true),
            settingsRepository = settingsRepository,
            nowPlaying = mockk<NowPlayingRepository>(relaxed = true),
            playbackSession = playbackSession,
            feedPreparationManager = feedPreparationManager,
            walletSession = walletSession,
            appContext = appContext,
        )
    }

    private fun fblMediaItem(manifestCid: String) = MediaItem(
        id = "0x" + "ab".repeat(32),
        kind = MediaKind.VIDEO,
        owner = WALLET_ADDRESS,
        title = "Multi-Part FBL Video",
        description = null,
        mimeType = "video/mp4",
        fileExtension = ".mp4",
        filenameHint = "Multi-Part FBL Video.mp4",
        sizeBytes = null,
        createdAt = Instant.fromEpochSeconds(1_700_000_000L),
        createdAtBlock = null,
        expiresAtBlock = null,
        pieceRef = PieceRef(
            pieceCid = manifestCid,
            size = 0L,
            providerServiceUrls = emptyList(),
        ),
        filecoinCid = null,
        encryptedCid = null,
        cidHash = null,
        gate = TokenGate(
            chain = "arbitrum",
            tokenAddress = "0x1111111111111111111111111111111111111111",
            threshold = 1.0,
        ),
        isEncrypted = true,
        encryptionMetadata = null,
        cidEncryptionMetadata = null,
        attestation = null,
        arkivStatus = ArkivStatus.FRESH,
        contentCacheStatus = ContentCacheStatus.UNCACHED,
        lastAccessedAt = null,
    )

    private fun buildFeeScheme2Blob(
        kek: ByteArray,
        cek: ByteArray,
        plaintext: ByteArray,
        chunkSize: Int,
        declareLength: Boolean = true,
    ): ByteArray {
        val baseNonce = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07)
        val protectedMap = CborValue.CborMap(
            linkedMapOf(
                CborValue.CborUnsigned(1L) to CborValue.CborNegative(Fee.ALG_STREAM),
                CborValue.CborUnsigned(5L) to CborValue.CborByteString(baseNonce),
                CborValue.CborUnsigned(16L) to CborValue.CborTextString(Fee.TYP_FEE),
                CborValue.CborNegative(-1L) to CborValue.CborUnsigned(chunkSize.toLong()),
                CborValue.CborNegative(-65789L) to CborValue.CborUnsigned(plaintext.size.toLong()),
            ).apply {
                if (!declareLength) remove(CborValue.CborNegative(-65789L))
            },
        )
        val protectedBytes = CborEncoder.encode(protectedMap)
        val wrappedCek = aesKeyWrap(kek, cek)
        val recipient = CborValue.CborArray(
            listOf(
                CborValue.CborByteString(ByteArray(0)),
                CborValue.CborMap(
                    linkedMapOf(
                        CborValue.CborUnsigned(1L) to CborValue.CborNegative(Fee.ALG_A256KW),
                    ),
                ),
                CborValue.CborByteString(wrappedCek),
            ),
        )
        val coseEncrypt = CborValue.CborTag(
            tag = 96L,
            value = CborValue.CborArray(
                listOf(
                    CborValue.CborByteString(protectedBytes),
                    CborValue.CborMap(emptyMap()),
                    CborValue.CborNull,
                    CborValue.CborArray(listOf(recipient)),
                ),
            ),
        )
        val envelopeBytes = CborEncoder.encode(coseEncrypt)
        val aad = CborEncoder.encode(
            CborValue.CborArray(
                listOf(
                    CborValue.CborTextString("Encrypt"),
                    CborValue.CborByteString(protectedBytes),
                    CborValue.CborByteString(ByteArray(0)),
                ),
            ),
        )

        val out = ByteArrayOutputStream()
        out.write(envelopeBytes)
        val chunkCount = maxOf(1, (plaintext.size + chunkSize - 1) / chunkSize)
        for (i in 0 until chunkCount) {
            val start = i * chunkSize
            val end = minOf(start + chunkSize, plaintext.size)
            val slice = plaintext.copyOfRange(start, end)
            val isLast = i == chunkCount - 1
            val nonce = ByteArray(12)
            System.arraycopy(baseNonce, 0, nonce, 0, 7)
            nonce[7] = ((i ushr 24) and 0xff).toByte()
            nonce[8] = ((i ushr 16) and 0xff).toByte()
            nonce[9] = ((i ushr 8) and 0xff).toByte()
            nonce[10] = (i and 0xff).toByte()
            nonce[11] = if (isLast) 0x01 else 0x00

            val gcm = Cipher.getInstance("AES/GCM/NoPadding")
            gcm.init(Cipher.ENCRYPT_MODE, SecretKeySpec(cek, "AES"), GCMParameterSpec(128, nonce))
            gcm.updateAAD(aad)
            out.write(gcm.doFinal(slice))
        }
        return out.toByteArray()
    }

    private fun aesKeyWrap(kek: ByteArray, plaintext: ByteArray): ByteArray {
        val aiv = ByteArray(8) { 0xA6.toByte() }
        val ecb = Cipher.getInstance("AES/ECB/NoPadding")
        ecb.init(Cipher.ENCRYPT_MODE, SecretKeySpec(kek, "AES"))
        val n = plaintext.size / 8
        var a = aiv.copyOf()
        val b = Array(n) { i -> plaintext.copyOfRange(i * 8, i * 8 + 8) }
        for (j in 0..5) {
            for (i in 1..n) {
                val block = ByteArray(16)
                System.arraycopy(a, 0, block, 0, 8)
                System.arraycopy(b[i - 1], 0, block, 8, 8)
                val enc = ecb.doFinal(block)
                val msb = enc.copyOfRange(0, 8)
                b[i - 1] = enc.copyOfRange(8, 16)
                val t = (n * j + i).toLong()
                a = ByteArray(8) { k ->
                    (msb[k].toInt() xor ((t ushr (8 * (7 - k))) and 0xff).toInt()).toByte()
                }
            }
        }
        val out = ByteArray(8 + plaintext.size)
        System.arraycopy(a, 0, out, 0, 8)
        for (i in 0 until n) System.arraycopy(b[i], 0, out, 8 + i * 8, 8)
        return out
    }

    private companion object {
        const val WALLET_ADDRESS = "0x2222222222222222222222222222222222222222"
    }
}
