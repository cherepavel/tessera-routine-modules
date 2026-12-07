package io.github.byzatic.tessera.industrial_pipeline.services.service_status_history;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonSyntaxException;
import com.google.gson.Strictness;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class StatusReasonParser {
    private static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();
    private static final Pattern AGGREGATED_REASON_SEPARATOR = Pattern.compile(" \\*\\|\\* ");
    private static final String DECIMAL = "[+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?";
    private static final Pattern CONDITION_REASON = Pattern.compile(
            "\\G(?<path>.+?) => (?<metricName>.+?) \\[DataId=(?<dataId>[^\\]]+)]="
                    + "\\s*(?<value>" + DECIMAL + ")\\s+matches (?<severity>WARNING|ALARM) condition "
                    + "(?<operator>[<>]=?|==|!=) (?<threshold>" + DECIMAL + ")(?: \\| |$)");
    private static final String MESSAGE_SEPARATOR = " => ";

    private StatusReasonParser() {
    }

    static JsonArray parse(String label) {
        String text = label.strip();
        if (text.startsWith("[") || text.startsWith("{") || text.startsWith("\"")) {
            JsonArray reasons = JSON.fromJson(text, JsonArray.class);
            if (reasons == null || !reasons.asList().stream().allMatch(JsonElement::isJsonObject)) {
                throw new JsonSyntaxException("Expected a JSON array of objects");
            }
            return reasons;
        }

        JsonArray reasons = new JsonArray();
        for (String part : AGGREGATED_REASON_SEPARATOR.split(text)) {
            String fragment = part.strip();
            Matcher matcher = CONDITION_REASON.matcher(fragment);
            int parsedEnd = 0;
            while (matcher.find()) {
                reasons.add(conditionReason(matcher));
                parsedEnd = matcher.end();
            }
            addMessage(reasons, fragment.substring(parsedEnd));
        }
        return reasons;
    }

    private static JsonObject conditionReason(Matcher matcher) {
        JsonObject reason = new JsonObject();
        reason.add("path", path(matcher.group("path")));
        reason.addProperty("dataId", matcher.group("dataId"));
        reason.addProperty("metricName", matcher.group("metricName"));
        reason.addProperty("severity", matcher.group("severity"));
        reason.addProperty("value", matcher.group("value"));
        JsonObject condition = new JsonObject();
        condition.addProperty("operator", matcher.group("operator"));
        condition.addProperty("threshold", matcher.group("threshold"));
        reason.add("condition", condition);
        return reason;
    }

    private static void addMessage(JsonArray reasons, String fragment) {
        int separator = fragment.indexOf(MESSAGE_SEPARATOR);
        String message = separator >= 0 ? fragment.substring(separator + MESSAGE_SEPARATOR.length()) : fragment;
        if (message.isBlank() || "Null".equalsIgnoreCase(message) || "[Can't find reason]".equals(message)) {
            return;
        }
        JsonObject reason = new JsonObject();
        if (separator >= 0) {
            reason.add("path", path(fragment.substring(0, separator)));
        }
        reason.addProperty("message", message);
        reasons.add(reason);
    }

    private static JsonArray path(String graphPath) {
        JsonArray path = new JsonArray();
        String separator = graphPath.contains(" -> ") ? " -> " : "\\.";
        for (String node : graphPath.split(separator, -1)) {
            path.add(node);
        }
        return path;
    }
}
