package dev.doublebook.core.payment;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param providerKey what we show to the provider
 * @param webhookSecret signs the notices of the provider
 * @param timeout how long one request to the provider may take
 * @param parallel requests to the provider at the same time
 * @param lease how long a payment is left alone after somebody has started to work on it. It has to
 *     be longer than the timeout
 * @param longestPause between 2 questions about the same payment
 * @param giveUpAfter how long after the end of a hold a payment may still turn up that the provider
 *     has not heard of
 */
@ConfigurationProperties("doublebook.payments")
public record PaymentProperties(
    URI providerUrl,
    String providerKey,
    String webhookSecret,
    Duration timeout,
    int parallel,
    Duration lease,
    Duration pollInterval,
    Duration longestPause,
    Duration giveUpAfter) {}
