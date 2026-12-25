package kr.kro.backas.web;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.jetbrains.annotations.Nullable;

@JsonIgnoreProperties(ignoreUnknown = true)
public record LiveCommand(@Nullable String action, @Nullable String text, @Nullable Double number) {

    double number(double lowest, double highest) {
        if (number == null || !Double.isFinite(number)) throw new IllegalArgumentException(action + " needs a number");
        return Math.max(lowest, Math.min(highest, number));
    }

    String requiredText() {
        if (text == null || text.isBlank()) throw new IllegalArgumentException(action + " needs text");
        return text.strip();
    }
}
