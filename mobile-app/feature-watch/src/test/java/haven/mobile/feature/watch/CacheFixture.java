package haven.mobile.feature.watch;

import cloud.filecoin.foc.cache.Config;
import cloud.filecoin.foc.cache.FocCache;
import cloud.filecoin.foc.cache.Retriever;

/** JVM-only store supplied by foc-cache; production uses the Android SQLite constructor. */
final class CacheFixture {
    private CacheFixture() {}

    static FocCache create(Config config, Retriever retriever) {
        return FocCache.Companion.forJvmTest(config, retriever, true);
    }
}
