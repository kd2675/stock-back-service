package stock.back.service.market.biz;

import web.common.core.utils.DeterministicSeed;

final class AutoMarketNamespacedSeed {

    private AutoMarketNamespacedSeed() {
    }

    static long derive(long parentSeed, String namespace) {
        if (namespace == null || namespace.isBlank()) {
            throw new IllegalArgumentException("Seed namespace is required");
        }
        return DeterministicSeed.fromUtf8(parentSeed + "|" + namespace);
    }
}
