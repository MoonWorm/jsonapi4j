package pro.api4.jsonapi4j.sampleapp.quarkus.demo;

import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import pro.api4.jsonapi4j.sampleapp.operations.UserDb;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Restores the seed data on a fixed interval, so a public instance anyone can write to keeps serving the users the
 * documentation links to.
 *
 * <p>Off unless {@code sampleapp.demo.reset-interval} is set, which only the {@code demo} profile does.
 */
@ApplicationScoped
public class DemoDataReset {

    @Inject
    UserDb userDb;

    @ConfigProperty(name = "sampleapp.demo.reset-interval")
    Optional<Duration> resetInterval;

    private ScheduledExecutorService scheduler;

    void onStart(@Observes StartupEvent event) {
        resetInterval.ifPresent(interval -> {
            scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "demo-data-reset");
                thread.setDaemon(true);
                return thread;
            });
            long periodMs = interval.toMillis();
            scheduler.scheduleAtFixedRate(userDb::reset, periodMs, periodMs, TimeUnit.MILLISECONDS);
        });
    }

    void onStop(@Observes ShutdownEvent event) {
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
    }

}
