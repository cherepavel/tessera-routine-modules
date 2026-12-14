package io.github.byzatic.tessera.industrial_pipeline.workflowroutine.status_evaluation.application;

import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.application.exception.RoutineExecutionException;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.application.model.FunctionArguments;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.application.model.StorageLocation;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.application.service.MetricFunctionHandler;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.application.service.RoutineWorkspace;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.domain.model.MetricLabel;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.domain.model.MetricSample;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.domain.service.MetricLabels;
import io.github.byzatic.tessera.industrial_pipeline.workflowroutine.status_evaluation.domain.NumericCondition;
import io.github.byzatic.tessera.industrial_pipeline.workflowroutine.status_evaluation.domain.StatusRules;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/** Maps DSL arguments and source metrics to exact domain comparisons. */
public final class StatusEvaluationFunctionHandler implements MetricFunctionHandler {
    private static final String UNKNOWN_OPERATING_STATE = "-1";

    @Override
    public MetricSample execute(String functionName, FunctionArguments arguments, String resultId,
                                RoutineWorkspace workspace) throws RoutineExecutionException {
        return switch (functionName) {
            case "EvaluateStatus" -> evaluateStatus(arguments, resultId, workspace);
            case "EvaluateOperatingState" -> evaluateOperatingState(arguments, resultId, workspace);
            case "AggregateOperatingState" -> aggregateOperatingState(arguments, resultId, workspace);
            case "ReadMeasurement" -> readMeasurement(arguments, workspace);
            case "EvaluateWorkingRange" -> evaluateWorkingRange(arguments, resultId, workspace);
            default -> throw new RoutineExecutionException("Unknown status-evaluation function: " + functionName);
        };
    }

    private static MetricSample evaluateStatus(FunctionArguments arguments, String resultId, RoutineWorkspace workspace)
            throws RoutineExecutionException {
        for (String key : List.of("DataId", "WarningThreshold", "WarningOperator",
                "AlarmThreshold", "AlarmOperator")) {
            if (arguments.all(key).size() > 1) {
                throw new IllegalArgumentException("Argument must be specified once: " + key);
            }
        }
        StatusRules rules = new StatusRules(condition(arguments, "Warning"), condition(arguments, "Alarm"));
        String dataId = arguments.required("DataId");
        MetricSample source = workspace.metric(dataId);
        BigDecimal value = decimal(source.value().trim(), "Metric " + dataId);
        StatusRules.Evaluation evaluation = rules.evaluate(value);
        String metricName = metricName(arguments, resultId);
        List<MetricLabel> labels = MetricLabels.remove(
                MetricLabels.upsert(source.labels(), arguments.prometheusLabels()), Set.of("reason"));
        if (evaluation.condition().isPresent()) {
            String reason = workspace.graphPath() + " => " + source.name() + " [DataId=" + dataId + "]="
                    + source.value() + " matches " + evaluation.severity().name() + " condition "
                    + evaluation.condition().orElseThrow().describe();
            labels = MetricLabels.upsert(labels, List.of(new MetricLabel("reason", reason, "=")));
        }
        return new MetricSample(metricName, evaluation.severity().value(), Instant.now(), labels);
    }

    private static MetricSample evaluateOperatingState(FunctionArguments arguments, String resultId,
                                                       RoutineWorkspace workspace) {
        List<String> dataIds = arguments.all("DataId");
        if (dataIds.size() != 1) throw new IllegalArgumentException("Exactly one DataId is required");

        String dataId = dataIds.get(0);
        MetricSample source = workspace.metric(dataId);
        Optional<String> maxAge = arguments.optional("MaxAgeSeconds");
        Optional<BigDecimal> value = maxAge.isPresent()
                ? freshValue(source, Instant.now().minusSeconds(maxAgeSeconds(maxAge.orElseThrow())))
                : Optional.of(decimal(source.value().trim(), "Metric " + dataId));
        String state = value.map(number -> number.signum() > 0 ? "1" : "0").orElse(UNKNOWN_OPERATING_STATE);
        List<MetricLabel> labels = MetricLabels.remove(
                MetricLabels.upsert(source.labels(), arguments.prometheusLabels()), Set.of("reason"));
        return new MetricSample(metricName(arguments, resultId), state, source.createdAt(), labels);
    }

    private static MetricSample aggregateOperatingState(FunctionArguments arguments, String resultId,
                                                        RoutineWorkspace workspace) {
        List<String> dataIds = arguments.all("DataId");
        if (dataIds.isEmpty()) throw new IllegalArgumentException("At least one DataId is required");

        boolean running = false;
        boolean unknown = false;
        Instant latest = Instant.MIN;
        for (String id : dataIds) {
            MetricSample source = workspace.metric(id);
            switch (source.value()) {
                case "1" -> running = true;
                case "0" -> { }
                case UNKNOWN_OPERATING_STATE -> unknown = true;
                default -> throw new IllegalArgumentException("Operating state must be -1, 0 or 1 for " + id);
            }
            if (source.createdAt().isAfter(latest)) latest = source.createdAt();
        }
        var labels = MetricLabels.remove(arguments.prometheusLabels(), Set.of("reason"));
        String state = running ? "1" : unknown ? UNKNOWN_OPERATING_STATE : "0";
        return new MetricSample(metricName(arguments, resultId), state, latest, labels);
    }

    private static MetricSample readMeasurement(FunctionArguments arguments, RoutineWorkspace workspace) {
        String dataId = arguments.required("SourceDataId");
        var location = StorageLocation.global(arguments.required("SourceStorage"), dataId);
        MetricSample source;
        try {
            source = workspace.load(location);
        } catch (RoutineExecutionException e) {
            source = new MetricSample(dataId, "NaN", Instant.EPOCH, List.of());
        }
        return source.withLabels(MetricLabels.upsert(source.labels(), arguments.prometheusLabels()));
    }

    private static MetricSample evaluateWorkingRange(FunctionArguments arguments, String resultId,
                                                     RoutineWorkspace workspace) {
        List<String> dataIds = arguments.all("DataId");
        if (dataIds.size() != 2 || dataIds.get(0).equals(dataIds.get(1))) {
            throw new IllegalArgumentException("Expected two distinct DataIds: measurement, then operating state");
        }
        BigDecimal min = decimal(arguments.required("Min"), "Min");
        BigDecimal max = decimal(arguments.required("Max"), "Max");
        boolean exclusiveMin = switch (arguments.optional("MinOperator").orElse(">=")) {
            case ">=" -> false;
            case ">" -> true;
            default -> throw new IllegalArgumentException("MinOperator must be >= or >");
        };
        if (min.compareTo(max) > 0 || exclusiveMin && min.compareTo(max) == 0) {
            throw new IllegalArgumentException("Working range must include at least one value");
        }

        Instant now = Instant.now();
        Instant oldest = now.minusSeconds(maxAgeSeconds(arguments.required("MaxAgeSeconds")));
        MetricSample measurement = workspace.metric(dataIds.get(0));
        MetricSample operating = workspace.metric(dataIds.get(1));
        String state = workingRangeState(measurement, operating, oldest, min, max, exclusiveMin);
        String code = switch (state) {
            case "no_data" -> "-2";
            case "skipped" -> "-1";
            case "normal" -> "0";
            default -> "1";
        };
        List<MetricLabel> labels = MetricLabels.remove(
                MetricLabels.upsert(measurement.labels(), arguments.prometheusLabels()), Set.of("reason"));
        labels = MetricLabels.upsert(labels, List.of(new MetricLabel("check_state", state, "=")));
        return new MetricSample(metricName(arguments, resultId), code, now, labels);
    }

    private static String workingRangeState(MetricSample measurement, MetricSample operating, Instant oldest,
                                            BigDecimal min, BigDecimal max, boolean exclusiveMin) {
        if (operating.createdAt().isBefore(oldest)) return "no_data";
        if ("0".equals(operating.value())) return "skipped";
        if (!"1".equals(operating.value())) return "no_data";

        Optional<BigDecimal> current = freshValue(measurement, oldest);
        if (current.isEmpty()) return "no_data";
        var value = current.orElseThrow();
        int lower = value.compareTo(min);
        if (lower < 0 || exclusiveMin && lower == 0) return "below_min";
        return value.compareTo(max) > 0 ? "above_max" : "normal";
    }

    private static Optional<BigDecimal> freshValue(MetricSample metric, Instant oldest) {
        if (metric.createdAt().isBefore(oldest)) return Optional.empty();
        try {
            return Optional.of(new BigDecimal(metric.value().trim()));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    private static long maxAgeSeconds(String value) {
        long seconds = Long.parseLong(value);
        if (seconds <= 0) throw new IllegalArgumentException("MaxAgeSeconds must be positive");
        return seconds;
    }

    private static String metricName(FunctionArguments arguments, String resultId) {
        if (arguments.all("MetricName").size() > 1) {
            throw new IllegalArgumentException("Argument must be specified once: MetricName");
        }
        String name = arguments.optional("MetricName").orElse(resultId.toLowerCase(Locale.ROOT));
        if (name.isBlank()) throw new IllegalArgumentException("MetricName must not be blank");
        return name;
    }

    private static Optional<NumericCondition> condition(FunctionArguments arguments, String prefix) {
        Optional<String> threshold = arguments.optional(prefix + "Threshold");
        Optional<String> operator = arguments.optional(prefix + "Operator");
        if (threshold.isEmpty()) {
            if (operator.isPresent()) {
                throw new IllegalArgumentException(prefix + "Operator requires " + prefix + "Threshold");
            }
            return Optional.empty();
        }
        return Optional.of(new NumericCondition(
                NumericCondition.Operator.fromSymbol(operator.orElse(">=")),
                decimal(threshold.get(), prefix + "Threshold")
        ));
    }

    private static BigDecimal decimal(String value, String description) {
        try {
            return new BigDecimal(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(description + " must be a finite decimal number: " + value, e);
        }
    }
}
