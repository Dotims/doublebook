package dev.doublebook.core.payment;

import dev.doublebook.core.payment.Payments.Task;
import dev.doublebook.core.payment.ProviderClient.NoAnswer;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Brings every payment to its end, however often this process dies on the way. What is left to do
 * is in the database, and each question to the provider can be asked again without any harm.
 */
@Component
class PaymentDriver {

  private static final Logger LOG = LoggerFactory.getLogger(PaymentDriver.class);

  private final Payments payments;
  private final ProviderClient provider;
  private final Settlement settlement;
  private final PaymentProperties properties;
  private final Semaphore room;
  private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();

  PaymentDriver(
      Payments payments,
      ProviderClient provider,
      Settlement settlement,
      PaymentProperties properties) {
    this.payments = payments;
    this.provider = provider;
    this.settlement = settlement;
    this.properties = properties;
    this.room = new Semaphore(properties.parallel());
  }

  /** In the buyer's own request, so a provider that answers at once needs no second request. */
  void firstTry(UUID purchaseId) {
    payments.take(purchaseId).ifPresent(this::advance);
  }

  @Scheduled(fixedDelayString = "${doublebook.payments.poll-interval}")
  void poll() {
    int free = room.drainPermits();
    List<Task> due = List.of();
    try {
      due = free == 0 ? due : payments.takeDue(free);
    } finally {
      room.release(free - due.size());
    }
    for (Task task : due) {
      workers.execute(() -> {
        try {
          advance(task);
        } catch (RuntimeException e) {
          LOG.warn("Payment {} is tried again when its lease ends", task.purchaseId(), e);
        } finally {
          room.release();
        }
      });
    }
  }

  private void advance(Task task) {
    Duration pause = pause(task.tries());
    try {
      Optional<Facts> facts = ask(task);
      if (facts.isPresent()) {
        settlement.apply(task, facts.get(), pause);
        return;
      }
      payments.note(task, Facts.NEVER_ARRIVED.step(), null);
    } catch (NoAnswer e) {
      LOG.info("No answer about payment {}: {}", task.purchaseId(), e.getMessage());
      payments.note(task, e.step(), null);
    }
    payments.tryAgain(task, pause);
  }

  /** Empty if the provider does not know the payment and a lost request may still arrive. */
  private Optional<Facts> ask(Task task) throws NoAnswer {
    boolean pending = task.status().equals("PENDING");
    boolean wanted = pending && !task.overdue();
    String id = task.providerId();
    if (id == null && wanted) {
      return Optional.of(
          provider.create(
              task.purchaseId(), task.eventId(), task.amountCents(), task.card(), task.deadline()));
    }
    if (id == null) {
      Optional<Facts> found = provider.find(task.purchaseId());
      if (found.isEmpty()) {
        return task.givenUp() ? Optional.of(Facts.NEVER_ARRIVED) : Optional.empty();
      }
      id = found.get().id();
    }
    if ((pending && !wanted) || task.status().equals("FAILED")) {
      // Only the provider knows whether the money was faster, so its answer settles that race.
      return Optional.of(provider.cancel(id));
    }
    Facts facts = provider.read(id);
    int kept = facts.capturedCents() - facts.refundedCents();
    boolean giveBack = task.status().equals("REFUND_PENDING") && kept > 0;
    return Optional.of(
        giveBack ? provider.refund(id, task.purchaseId(), facts.refundedCents(), kept) : facts);
  }

  private Duration pause(int tries) {
    Duration pause = Duration.ofSeconds(1L << Math.min(tries - 1, 10));
    return pause.compareTo(properties.longestPause()) < 0 ? pause : properties.longestPause();
  }

  @PreDestroy
  void stop() throws InterruptedException {
    workers.shutdown();
    workers.awaitTermination(properties.lease().toMillis(), TimeUnit.MILLISECONDS);
  }
}
