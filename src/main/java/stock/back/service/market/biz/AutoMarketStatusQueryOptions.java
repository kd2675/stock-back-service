package stock.back.service.market.biz;

record AutoMarketStatusQueryOptions(
        boolean includeConfigs,
        boolean includeParticipantProfileConfigs,
        boolean includeRuntimeMetrics,
        boolean includeSalaryEligibility
) {

    static AutoMarketStatusQueryOptions of(
            boolean includeConfigs,
            boolean includeParticipantProfileConfigs,
            boolean includeRuntimeMetrics,
            boolean includeSalaryEligibility
    ) {
        return new AutoMarketStatusQueryOptions(
                includeConfigs,
                includeParticipantProfileConfigs,
                includeRuntimeMetrics,
                includeSalaryEligibility
        );
    }

    boolean shouldLoadConfigs() {
        return includeConfigs;
    }

    boolean summaryOnly() {
        return !shouldLoadConfigs()
                && !includeParticipantProfileConfigs
                && !includeRuntimeMetrics;
    }

}
