package dev.doublebook.core.sale;

import org.springframework.context.ApplicationContext;

/** Lets the tests of other packages run the cleanup job when they want it to run. */
public final class TestReaper {

  private TestReaper() {}

  public static void run(ApplicationContext core) {
    core.getBean(HoldReaper.class).reap();
  }
}
