package dev.doublebook.core.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import dev.doublebook.core.IntegrationTest;
import dev.doublebook.core.Turns;
import dev.doublebook.core.api.ApiException;
import dev.doublebook.core.catalog.Catalog;
import dev.doublebook.core.payment.Payments.Task;
import dev.doublebook.core.payment.SaleModel.Answer;
import dev.doublebook.core.payment.SaleModel.Checkout;
import dev.doublebook.core.payment.SaleModel.Hold;
import dev.doublebook.core.payment.SaleModel.Reap;
import dev.doublebook.core.payment.SaleModel.Release;
import dev.doublebook.core.payment.SaleModel.Says;
import dev.doublebook.core.payment.SaleModel.Step;
import dev.doublebook.core.payment.SaleModel.Wait;
import dev.doublebook.core.sale.HoldService;
import dev.doublebook.core.sale.TestReaper;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Up to 4 operations overlap, statement by statement, on 3 seats that 3 buyers want. The answers
 * and the tables have to be what the same operations give if they come one after the other in some
 * order, and a model without a database says what that is. The clock stands still while they
 * overlap.
 */
class InterleavingTest extends IntegrationTest {

  /** One run is a new event and a few groups of operations. */
  private static final int RUNS =
      Integer.parseInt(System.getenv().getOrDefault("INTERLEAVING_RUNS", "200"));

  /** The seed of a failed run, to see it again. */
  private static final String SEED = System.getenv("INTERLEAVING_SEED");

  private static final int GROUPS = 3;
  private static final int BUYERS = 3;

  /** A result that no order explains. */
  private record Problem(List<List<Step>> steps, String story) {}

  @TestConfiguration
  static class WatchedDatabase {

    @Bean
    static BeanPostProcessor watchTheDataSource() {
      return new BeanPostProcessor() {
        @Override
        public Object postProcessAfterInitialization(Object bean, String name) {
          return bean instanceof DataSource source ? Turns.watched(source) : bean;
        }
      };
    }
  }

  @Autowired Catalog catalog;
  @Autowired HoldService holds;
  @Autowired CheckoutService checkouts;
  @Autowired Settlement settlement;
  @Autowired ApplicationContext core;
  @Autowired TransactionTemplate tx;

  private int waits;

  @BeforeEach
  void takeTheClock() {
    jdbc.sql("CREATE TABLE test_clock AS SELECT date_trunc('second', db_now()) AS now").update();
    setClock("(SELECT now FROM test_clock)");
  }

  @AfterEach
  void giveTheClockBack() {
    setClock("clock_timestamp()");
    jdbc.sql("DROP TABLE test_clock").update();
  }

  private void setClock(String expression) {
    jdbc.sql(
            """
            CREATE OR REPLACE FUNCTION db_now() RETURNS timestamptz LANGUAGE sql VOLATILE
            RETURN %s
            """
                .formatted(expression))
        .update();
  }

  @Test
  void overlappingOperationsEndAsIfTheyHadTakenTurns() throws Exception {
    long seed = SEED == null ? new Random().nextLong() : Long.parseLong(SEED);
    for (int i = 0; i < RUNS; i++) {
      Random random = new Random(seed + i);
      Problem problem = run(randomSteps(random), random);
      if (problem != null) {
        fail("Run %d, seed %d. %s", i + 1, seed + i, shortest(problem, random).story());
      }
    }
    assertThat(waits).as("how often one operation had to wait for another one").isPositive();
  }

  private static List<List<Step>> randomSteps(Random random) {
    // How it would go if nothing overlapped. It is only used to pick steps that make sense.
    SaleModel likely = new SaleModel();
    List<Step> earlier = new ArrayList<>();
    List<List<Step>> groups = new ArrayList<>();
    for (Step step : beginning(random)) {
      likely.does(step);
      earlier.add(step);
      groups.add(List.of(step));
    }
    for (int i = 0; i < GROUPS; i++) {
      List<Step> group = new ArrayList<>();
      List<Integer> ends = likely.ends();
      if (!ends.isEmpty() && random.nextInt(4) == 0) {
        int end = ends.get(random.nextInt(ends.size()));
        group.add(new Wait(Math.max(1, end + random.nextInt(-1, 2))));
      } else {
        // Operations on the same hold are the ones that get in each other's way.
        List<Integer> known = List.copyOf(likely.holds()).reversed();
        int hold = known.isEmpty() ? 0 : known.get(random.nextInt(Math.min(3, known.size())));
        int size = random.nextInt(2, 5);
        while (group.size() < size) {
          Step step = randomStep(random, hold, earlier);
          if (likely.knows(step) && !(step instanceof Wait)) {
            group.add(step);
            earlier.add(step);
          }
        }
      }
      group.forEach(likely::does);
      groups.add(group);
    }
    return groups;
  }

  /** Chance alone rarely gets to a payment that takes longer than its hold. */
  private static List<Step> beginning(Random random) {
    Step hold = new Hold(1, 0, List.of(1, 2));
    Step checkout = new Checkout(2, 1);
    int around = random.nextInt(-1, 3);
    return switch (random.nextInt(6)) {
      case 0 -> List.of();
      case 1 -> List.of(hold);
      case 2 -> List.of(hold, checkout);
      case 3 -> List.of(hold, new Wait(SaleModel.HOLD + around));
      default -> List.of(hold, checkout, new Wait(SaleModel.HOLD + SaleModel.PAY + around));
    };
  }

  private static Step randomStep(Random random, int hold, List<Step> earlier) {
    int number = earlier.size() + 1;
    return switch (random.nextInt(14)) {
      case 0, 1, 2, 3 -> new Hold(number, random.nextInt(BUYERS), randomSeats(random));
      case 4, 5 -> new Checkout(number, hold);
      case 6 -> earlier.isEmpty() ? new Reap() : earlier.get(random.nextInt(earlier.size()));
      case 7 -> new Release(hold);
      case 8, 9, 10 -> new Reap();
      default ->
          new Answer(
              hold,
              random.nextBoolean()
                  ? Says.TOOK_ALL
                  : Says.values()[random.nextInt(Says.values().length)]);
    };
  }

  private static List<Integer> randomSeats(Random random) {
    List<Integer> seats = new ArrayList<>(List.of(1, 2, 3));
    Collections.shuffle(seats, random);
    return seats.subList(0, 1 + random.nextInt(2)).stream().sorted().toList();
  }

  /** Leaves out what is not needed for the failure, as far as a few tries for each part tell. */
  private Problem shortest(Problem problem, Random random) throws InterruptedException {
    Problem shortest = problem;
    for (int group = problem.steps().size() - 1; group >= 0; group--) {
      for (int part = problem.steps().get(group).size() - 1; part >= 0; part--) {
        List<List<Step>> less = new ArrayList<>(shortest.steps());
        List<Step> smaller = new ArrayList<>(less.get(group));
        smaller.remove(part);
        less.set(group, smaller);
        for (int tries = 0; tries < 15; tries++) {
          Problem still = run(less, random);
          if (still != null) {
            shortest = still;
            break;
          }
        }
      }
    }
    return shortest;
  }

  /** Runs the groups on a new event, one group after the other, and stops at the first problem. */
  private Problem run(List<List<Step>> groups, Random random) throws InterruptedException {
    // Otherwise the cleanup job would also work on what is left of earlier runs.
    jdbc.sql("UPDATE hold SET status = 'RELEASED' WHERE status = 'ACTIVE'").update();
    SaleModel model = new SaleModel();
    Real real = new Real();
    List<String> story = new ArrayList<>();
    for (List<Step> group : groups) {
      List<Step> steps = group.stream().filter(model::knows).toList();
      if (steps.isEmpty()) {
        continue;
      }
      List<Supplier<String>> work = new ArrayList<>();
      steps.forEach(step -> work.add(() -> real.does(step)));
      Turns.Result told = new Turns(jdbc, random).take(work);
      waits += told.waits();
      List<String> state = real.state();

      SaleModel next = explain(model, steps, told.answers(), state);
      if (next == null) {
        return new Problem(
            groups,
            """
            No order explains these answers:
            %s
            to these operations:
            %s
            after these ones:
            %s
            The tables said before:
            %s
            and afterwards:
            %s
            The statements were:
            %s
            """
                .formatted(
                    String.join("\n", told.answers()),
                    lines(steps),
                    String.join("\n", story),
                    String.join("\n", model.state()),
                    String.join("\n", state),
                    String.join("\n", told.trace())));
      }
      model = next;
      for (int i = 0; i < steps.size(); i++) {
        story.add((i == 0 ? "- " : "  ") + steps.get(i) + " " + told.answers().get(i));
      }
    }
    return null;
  }

  private static String lines(List<Step> steps) {
    return String.join("\n", steps.stream().map(Step::toString).toList());
  }

  /** The cleanup job on its own has to end every hold that has expired. */
  private static SaleModel explain(
      SaleModel before, List<Step> steps, List<String> answers, List<String> state) {
    boolean mayReapInParts = steps.size() > 1 && steps.contains(new Reap());
    return explain(before, steps, answers, state, mayReapInParts);
  }

  /**
   * Looks for an order that gives these answers and this state.
   *
   * @param reaping the cleanup job takes one hold after the other and skips those that somebody
   *     works on, so its steps are looked for between the others
   */
  private static SaleModel explain(
      SaleModel before,
      List<Step> steps,
      List<String> answers,
      List<String> state,
      boolean reaping) {
    if (steps.isEmpty() && before.state().equals(state)) {
      return before;
    }
    for (int i = 0; i < steps.size(); i++) {
      SaleModel next = new SaleModel(before);
      boolean partly = reaping && steps.get(i) instanceof Reap;
      Set<String> right = partly ? Set.of("ok") : next.does(steps.get(i));
      if (right.contains(answers.get(i))) {
        SaleModel end = explain(next, without(steps, i), without(answers, i), state, reaping);
        if (end != null) {
          return end;
        }
      }
    }
    for (int hold : reaping ? before.expired() : List.<Integer>of()) {
      SaleModel next = new SaleModel(before);
      next.expire(hold);
      SaleModel end = explain(next, steps, answers, state, true);
      if (end != null) {
        return end;
      }
    }
    return null;
  }

  private static <T> List<T> without(List<T> all, int index) {
    List<T> rest = new ArrayList<>(all);
    rest.remove(index);
    return rest;
  }

  /** The services and the database. */
  private final class Real {
    private final long event =
        catalog.createEvent(
            "interleaving",
            Catalog.Layout.single(SaleModel.SEATS),
            SaleModel.HOLD,
            SaleModel.PRICE);
    private final OffsetDateTime start =
        jdbc.sql("SELECT db_now()").query(OffsetDateTime.class).single();
    private final List<UUID> buyers =
        Stream.generate(InterleavingTest.this::newBuyer).limit(BUYERS).toList();
    private final Map<Integer, UUID> holdIds = new ConcurrentHashMap<>();
    private final Map<Integer, Integer> owners = new ConcurrentHashMap<>();
    private final Map<Integer, UUID> purchaseIds = new ConcurrentHashMap<>();

    String does(Step step) {
      try {
        switch (step) {
          case Hold hold -> {
            UUID id =
                holds
                    .create(buyers.get(hold.buyer()), event, hold.seats(), key(hold.request()))
                    .body()
                    .holdId();
            owners.put(hold.request(), hold.buyer());
            return isNew(holdIds.put(hold.request(), id), id);
          }
          case Release release -> holds.release(buyer(release.hold()), holdIds.get(release.hold()));
          case Checkout checkout -> {
            UUID id = begin(checkout);
            return isNew(purchaseIds.put(checkout.hold(), id), id);
          }
          case Answer answer -> {
            UUID purchase = purchaseIds.get(answer.hold());
            settlement.apply(
                nobodysTask(purchase), answer.says().about(price(purchase)), Duration.ZERO);
          }
          case Reap reap -> TestReaper.run(core);
          case Wait wait ->
              jdbc.sql("UPDATE test_clock SET now = now + make_interval(secs => :seconds)")
                  .param("seconds", wait.seconds())
                  .update();
        }
        return "ok";
      } catch (ApiException e) {
        return e.code();
      }
    }

    private String isNew(UUID earlier, UUID id) {
      return earlier == null || earlier.equals(id) ? "ok" : "ok, but with another id than before";
    }

    private UUID buyer(int hold) {
      return buyers.get(owners.get(hold));
    }

    private static String key(int request) {
      return "request-%04d".formatted(request);
    }

    private int price(UUID purchase) {
      return jdbc.sql("SELECT amount_cents FROM purchase WHERE id = :id")
          .param("id", purchase)
          .query(Integer.class)
          .single();
    }

    /** The driver of the core must not ask the real simulator about this purchase. */
    private UUID begin(Checkout checkout) {
      return tx.execute(status -> {
        UUID purchase =
            checkouts
                .begin(
                    buyer(checkout.hold()),
                    holdIds.get(checkout.hold()),
                    "ok",
                    key(checkout.request()))
                .body();
        jdbc.sql("UPDATE payment SET next_try_at = NULL WHERE purchase_id = :id")
            .param("id", purchase)
            .update();
        return purchase;
      });
    }

    private Task nobodysTask(UUID purchase) {
      return new Task(purchase, event, 0, "", "", null, start, false, false, 1, -1);
    }

    List<String> state() {
      List<String> lines = new ArrayList<>();
      Map<UUID, Integer> numbers = new ConcurrentHashMap<>();
      holdIds.forEach((number, id) -> numbers.put(id, number));
      jdbc.sql(
              """
              SELECT seat_no, status, hold_id,
                     CAST(extract(epoch FROM held_until - :start) AS int) AS deadline,
                     version = (SELECT count(*) FROM domain_event e
                                 WHERE e.event_id = s.event_id AND e.seat_no = s.seat_no) AS logged
                FROM seat s WHERE event_id = :event ORDER BY seat_no
              """)
          .param("start", start)
          .param("event", event)
          .query(rs -> {
            UUID hold = rs.getObject("hold_id", UUID.class);
            lines.add(
                SaleModel.seat(
                        rs.getInt("seat_no"),
                        rs.getString("status"),
                        hold == null ? null : numbers.getOrDefault(hold, -1),
                        rs.getInt("deadline"))
                    + (rs.getBoolean("logged")
                        ? ""
                        : ", but the log has another number of changes"));
          });
      jdbc
          .sql(
              """
              SELECT h.id, h.status,
                     CAST(extract(epoch FROM h.expires_at - :start) AS int) AS deadline,
                     COALESCE(u.status, 'none') AS purchase,
                     COALESCE(p.captured_cents, 0) AS captured,
                     COALESCE(p.refunded_cents, 0) AS refunded,
                     (SELECT count(*) FROM ticket t
                       WHERE t.purchase_id = u.id AND t.status = 'VALID') AS tickets
                FROM hold h
                LEFT JOIN purchase u ON u.hold_id = h.id
                LEFT JOIN payment p ON p.purchase_id = u.id
               WHERE h.event_id = :event
              """)
          .param("start", start)
          .param("event", event)
          .query((rs, n) ->
              Map.entry(
                  numbers.getOrDefault(rs.getObject("id", UUID.class), -1),
                  SaleModel.hold(
                      numbers.getOrDefault(rs.getObject("id", UUID.class), -1),
                      rs.getString("status"),
                      rs.getInt("deadline"),
                      rs.getString("purchase"),
                      rs.getInt("captured"),
                      rs.getInt("refunded"),
                      rs.getInt("tickets"))))
          .list()
          .stream()
          .sorted(Map.Entry.comparingByKey())
          .map(Map.Entry::getValue)
          .forEach(lines::add);
      return lines;
    }
  }
}
