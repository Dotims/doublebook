package dev.doublebook.core.identity;

import java.util.List;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
class WebConfig implements WebMvcConfigurer {

  private final BuyerArgumentResolver buyerResolver;

  WebConfig(BuyerArgumentResolver buyerResolver) {
    this.buyerResolver = buyerResolver;
  }

  @Override
  public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
    resolvers.add(buyerResolver);
  }
}
