package com.eam.catalog;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "eam.catalog.report-scheduler.enabled", havingValue = "true", matchIfMissing = true)
class ReportScheduler {
    private static final Logger LOG = LoggerFactory.getLogger(ReportScheduler.class);

    private final CatalogStore store;
    private final CatalogService service;

    ReportScheduler(CatalogStore store, CatalogService service) {
        this.store = store;
        this.service = service;
    }

    @Scheduled(fixedDelayString = "${eam.catalog.report-scheduler.poll-delay:PT30S}")
    void enqueueDue() {
        Instant cutoff = Instant.now().truncatedTo(ChronoUnit.MICROS);
        for (var schedule : store.dueSchedules(cutoff)) {
            try {
                service.enqueueDue(schedule.orgId(), schedule.item().id(), cutoff);
            } catch (RuntimeException ex) {
                LOG.error("Could not enqueue report schedule {}", schedule.item().id(), ex);
            }
        }
    }
}
