package com.tomato.live.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.auth.Caller;
import com.tomato.live.order.OrderStatus;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Answers support questions. Everything said about an order comes from tool results only.
 * An AI model (Gemini or Claude) writes the sentence when its key is configured. The answer is then checked against the
 * tool results; if it does not match, or the model is unavailable, a fixed template filled with the same facts is used instead.
 */
@Service
class SupportService {
    record ToolCall(String tool, Map<String, Object> result) {}
    record Answer(String answer, UUID orderId, String status, String answeredBy, List<ToolCall> toolCalls) {}

    private static final Logger log = LoggerFactory.getLogger(SupportService.class);
    private static final Pattern UUID_TEXT = Pattern.compile("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");
    private static final Pattern STATUS_WORD = Pattern.compile("\\b(PLACED|ACCEPTED|READY|PICKED_UP|DELIVERED|CANCELLED)\\b");
    private static final Pattern MINUTES = Pattern.compile("(\\d+)\\s*(?:-\\s*)?min");
    private static final Pattern AMOUNT = Pattern.compile("(?:₹|\\brs\\.?|\\binr)\\s*(\\d[\\d,]*(?:\\.\\d+)?)|(\\d[\\d,]*(?:\\.\\d+)?)\\s*(?:rupees|rs\\b)", Pattern.CASE_INSENSITIVE);
    /** Words that show a sentence is about the customer's own order. Such an answer must come from the tools. */
    private static final Pattern OWN_ORDER = Pattern.compile("\\b(my|your|the|this|mera|meri|mere|aapka|aapki|aapke|apka|apki)\\s+(\\w+\\s+)?(order|food|rider|delivery|meal|parcel|payment|refund)\\b"
            + "|\\b(where is it|is it late|on (its|the) way|delivered|cancell?ed|picked[ _]up|refunded)\\b|ऑर्डर|आर्डर|राइडर|खाना", Pattern.CASE_INSENSITIVE);
    private static final Pattern OFFER = Pattern.compile("(help|assist)( you)? with (your|the|this) (food )?(order|delivery)", Pattern.CASE_INSENSITIVE);
    private static final Pattern ABOUT_DETAILS = Pattern.compile("what (did|have) i|items|total|bill|cost|price|how much|cancel|refund|paid|payment");
    private static final Pattern ABOUT_DELAY = Pattern.compile("late|delay|why|slow|long|taking|stuck|kyu|kyun|der ");
    private static final Pattern ABOUT_STATUS = Pattern.compile("where|status|when|eta|track|arriv|reach|order|food|rider|kahan|kab");

    private final SupportTools tools;
    private final List<AiSupport> models;
    private final ObjectMapper json;

    SupportService(SupportTools tools, List<AiSupport> models, ObjectMapper json) {
        this.tools = tools;
        this.models = models;
        this.json = json;
    }

    Answer ask(Caller caller, String question, UUID named) {
        if (named == null) {
            Matcher m = UUID_TEXT.matcher(question);
            if (m.find()) named = UUID.fromString(m.group());
        }
        UUID orderId = tools.resolve(caller, named);      // 404 or 403 here if it does not exist or is not theirs

        for (AiSupport ai : models) {          // empty when no key is set
            List<ToolCall> calls = new ArrayList<>();
            try {
                String text = ai.answer(question, orderId, (tool, id) -> {
                    Map<String, Object> result = tools.run(tool, caller, id);
                    calls.add(new ToolCall(tool, result));
                    return write(result);
                });
                if (calls.isEmpty() ? general(question, text) : grounded(text, calls))
                    return new Answer(text, orderId, calls.isEmpty() ? null : status(calls), ai.name(), calls);
                log.warn("The answer from {} did not match the order data and was not used", ai.name());
            } catch (RuntimeException e) {
                log.warn("{} is unavailable: {}", ai.name(), e.toString());
            }
        }
        return template(caller, question.toLowerCase(Locale.ROOT) + " ", orderId);
    }

    /** An answer without tools is fine for "hello" or "what is a dosa?", but must not say anything about an order, a time or a price. */
    static boolean general(String question, String text) {
        String claims = OFFER.matcher(text).replaceAll("");       // "How can I help with your order?" claims nothing
        return !text.isBlank() && !OWN_ORDER.matcher(question).find() && !OWN_ORDER.matcher(claims).find()
                && !STATUS_WORD.matcher(text).find() && !MINUTES.matcher(text).find() && !AMOUNT.matcher(text).find();
    }

    /** True only if the answer names exactly the real status, and no minutes or prices that the tools did not return. */
    static boolean grounded(String text, List<ToolCall> calls) {
        if (text.isBlank() || calls.isEmpty()) return false;
        Set<String> said = STATUS_WORD.matcher(text).results().map(m -> m.group(1)).collect(Collectors.toSet());
        if (!said.equals(Set.of(status(calls)))) return false;
        Set<String> known = calls.stream().flatMap(c -> c.result().entrySet().stream())
                .filter(e -> e.getKey().endsWith("minutes") && e.getValue() != null).map(e -> e.getValue().toString()).collect(Collectors.toSet());
        if (!MINUTES.matcher(text).results().allMatch(m -> known.contains(m.group(1)))) return false;
        Set<BigDecimal> prices = calls.stream().flatMap(c -> prices(c.result())).map(BigDecimal::stripTrailingZeros).collect(Collectors.toSet());
        return AMOUNT.matcher(text).results().map(m -> m.group(1) != null ? m.group(1) : m.group(2))
                .allMatch(a -> prices.contains(new BigDecimal(a.replace(",", "")).stripTrailingZeros()));
    }

    /** The total, each item's price, and the price of all pieces of that item. */
    private static Stream<BigDecimal> prices(Map<String, Object> result) {
        Stream<BigDecimal> total = Stream.ofNullable(result.get("total")).map(t -> new BigDecimal(t.toString()));
        List<?> items = result.get("items") instanceof List<?> l ? l : List.of();
        return Stream.concat(total, items.stream().map(i -> (Map<?, ?>) i).filter(i -> i.get("price") != null).flatMap(i -> {
            BigDecimal price = new BigDecimal(i.get("price").toString());
            return Stream.of(price, price.multiply(new BigDecimal(i.get("qty").toString())));
        }));
    }

    private static String status(List<ToolCall> calls) {
        return (String) calls.getLast().result().get("status");
    }

    private Answer template(Caller caller, String question, UUID orderId) {
        List<ToolCall> calls = new ArrayList<>();
        boolean delay = ABOUT_DELAY.matcher(question).find();
        boolean details = !delay && ABOUT_DETAILS.matcher(question).find();
        if (!delay && !details && !ABOUT_STATUS.matcher(question).find()) {
            return new Answer("I can tell you where your order is, why it is late, what you ordered and whether you can cancel it.", orderId, null, "template", calls);
        }
        Map<String, Object> s = tools.run(SupportTools.STATUS, caller, orderId);
        calls.add(new ToolCall(SupportTools.STATUS, s));
        String text = where(s);
        if (delay) {
            Map<String, Object> d = tools.run(SupportTools.DELAY, caller, orderId);
            calls.add(new ToolCall(SupportTools.DELAY, d));
            text += " " + why(d);
        }
        if (details) {
            Map<String, Object> d = tools.run(SupportTools.DETAILS, caller, orderId);
            calls.add(new ToolCall(SupportTools.DETAILS, d));
            text += " " + what(d);
        }
        return new Answer(text, orderId, (String) s.get("status"), "template", calls);
    }

    private static String where(Map<String, Object> s) {
        String eta = " Estimated time left: " + s.get("eta_minutes") + " min.";
        return switch (OrderStatus.valueOf((String) s.get("status"))) {
            case PLACED -> "Your order is PLACED. " + ("PAID".equals(s.get("payment_status"))
                    ? "It is paid and waiting for the restaurant to accept it." : "We are waiting for the payment to be confirmed.") + eta;
            case ACCEPTED -> "Your order is ACCEPTED and " + s.get("restaurant") + " is preparing it." + eta;
            case READY -> "Your food is READY at " + s.get("restaurant") + ". " + (Boolean.TRUE.equals(s.get("rider_assigned"))
                    ? "A rider is on the way to collect it." : "We are finding a rider.") + eta;
            case PICKED_UP -> "Your order is PICKED_UP and the rider is on the way to you." + eta;
            case DELIVERED -> "Your order is DELIVERED (at " + s.get("delivered_at") + ").";
            case CANCELLED -> "Your order is CANCELLED." + ("REFUND_PENDING".equals(s.get("payment_status")) ? " Your refund is pending." : "");
        };
    }

    private static String why(Map<String, Object> d) {
        List<?> reasons = (List<?>) d.get("reasons");
        String because = reasons.isEmpty() ? "" : String.join("; ", reasons.stream().map(Object::toString).toList());
        if (Boolean.TRUE.equals(d.get("late")))
            return "It is about " + d.get("late_by_minutes") + " min later than promised because " + because + ".";
        if ("CANCELLED".equals(d.get("status"))) return "";
        return "It is not late against the promised time." + (because.isEmpty() ? "" : " One step was slower than planned: " + because + ".");
    }

    private static String what(Map<String, Object> d) {
        String items = ((List<?>) d.get("items")).stream().map(i -> (Map<?, ?>) i).map(i -> i.get("qty") + " × " + i.get("name")).collect(Collectors.joining(", "));
        return "You ordered " + items + " for ₹" + d.get("total") + ". "
                + (Boolean.TRUE.equals(d.get("customer_can_cancel")) ? "You can still cancel it." : "It can no longer be cancelled by you.");
    }

    private String write(Object o) {
        try {
            return json.writeValueAsString(o);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
