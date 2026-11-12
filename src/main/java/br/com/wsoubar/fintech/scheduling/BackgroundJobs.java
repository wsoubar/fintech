package br.com.wsoubar.fintech.scheduling;

import br.com.wsoubar.fintech.events.EventDelivery;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.*;

@Configuration
@EnableScheduling
@ConditionalOnProperty(name="app.jobs.enabled",havingValue="true",matchIfMissing=true)
public class BackgroundJobs {
    private final ScheduleService schedules;
    private final EventDelivery events;
    public BackgroundJobs(ScheduleService schedules, EventDelivery events) {
        this.schedules=schedules; this.events=events;
    }
    @Scheduled(fixedDelay=1000) public void execute() { schedules.runOne(); }
    @Scheduled(fixedDelay=1000) public void publish() { events.publishOne(); }
    @Scheduled(fixedDelay=1000) public void consume() { events.consume(); }
}
