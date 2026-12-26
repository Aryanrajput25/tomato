package com.tomato;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
public record Settings(Environment env) {
  public String text(String key, String fallback) {
    return env.getProperty(key, fallback);
  }

  public int number(String key, int fallback) {
    return env.getProperty(key, Integer.class, fallback);
  }

  public double decimal(String key, double fallback) {
    return env.getProperty(key, Double.class, fallback);
  }

  public boolean flag(String key, boolean fallback) {
    return env.getProperty(key, Boolean.class, fallback);
  }
}
