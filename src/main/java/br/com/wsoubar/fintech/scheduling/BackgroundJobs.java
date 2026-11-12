package br.com.wsoubar.fintech.scheduling;

import br.com.wsoubar.fintech.events.EventDelivery;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.*;

@Configuration
@EnableScheduling
@ConditionalOnProperty(name="app.jobs.enabled",havingValue="true",matchIfMissing=true)
public class BackgroundJobs {
    private final br.com.wsoubar.fintech.operations.OperationalMonitor monitor;
    private final ScheduleService schedules;
    private final EventDelivery events;
    private final br.com.wsoubar.fintech.transfers.TransferService transfers;
    public BackgroundJobs(ScheduleService schedules, EventDelivery events, br.com.wsoubar.fintech.transfers.TransferService transfers, br.com.wsoubar.fintech.operations.OperationalMonitor monitor) {
        this.monitor=monitor;
        this.transfers=transfers; this.schedules=schedules; this.events=events;
    }
    @Scheduled(fixedDelayString="${app.monitor.interval-ms:15000}") public void reconcile() { monitor.refresh(); }
    @Scheduled(fixedDelay=1000) public void expire() { transfers.expireFraud(); }
    @Scheduled(fixedDelay=1000) public void execute() { schedules.runOne(); }
    @Scheduled(fixedDelay=1000) public void publish() { events.publishOne(); }
    @Scheduled(fixedDelay=1000) public void consume() { events.consume(); }
}
