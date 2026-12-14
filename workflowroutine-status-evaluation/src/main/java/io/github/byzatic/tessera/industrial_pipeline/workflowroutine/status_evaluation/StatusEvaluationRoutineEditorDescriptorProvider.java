package io.github.byzatic.tessera.industrial_pipeline.workflowroutine.status_evaluation;

import com.google.auto.service.AutoService;
import io.github.byzatic.tessera.lib.configio.unified.spi.routine.BduiWidgetIds;
import io.github.byzatic.tessera.lib.configio.unified.spi.routine.RoutineEditorDescriptor;
import io.github.byzatic.tessera.lib.configio.unified.spi.routine.RoutineEditorDescriptorProvider;
import io.github.byzatic.tessera.lib.configio.unified.spi.routine.RoutineFunctionDescriptor;

import java.util.List;

/** Declares status evaluation using existing input, parameter and output widgets. */
@AutoService(RoutineEditorDescriptorProvider.class)
public final class StatusEvaluationRoutineEditorDescriptorProvider implements RoutineEditorDescriptorProvider {
    private static final List<String> WIDGETS = List.of(
            BduiWidgetIds.FUNC_ENV, BduiWidgetIds.FUNC_INPUT_DATA, BduiWidgetIds.FUNC_OUTPUT_DATA);

    @Override
    public RoutineEditorDescriptor getDescriptor() {
        return RoutineEditorDescriptor.newBuilder()
                .routineId("StatusEvaluationWorkflowRoutine")
                .displayName("Status Evaluation")
                .description("Evaluates alarm levels and operating states.")
                .functions(List.of(RoutineFunctionDescriptor.newBuilder()
                        .functionId("EvaluateStatus")
                        .displayName("Evaluate status")
                        .description("Evaluates one DataId against WarningThreshold/AlarmThreshold. "
                                + "Operators default to >= and support >, >=, <, <=, ==, !=. "
                                + "At least one threshold is required; alarm wins. Invalid or missing data fails execution. "
                                + "MetricName defaults to the lower-case result ID.")
                        .bduiWidgetIds(WIDGETS)
                        .argumentIds(List.of("DataId", "MetricName", "WarningThreshold", "WarningOperator",
                                "AlarmThreshold", "AlarmOperator", "PromLabel_*"))
                        .build(),
                        function("EvaluateOperatingState", "Evaluate operating state",
                                "Returns 1 for a positive input or 0 otherwise. MaxAgeSeconds enables -1 for no data.",
                                WIDGETS, "DataId", "MetricName", "MaxAgeSeconds", "PromLabel_*"),
                        operatingFunction("AggregateOperatingState", "Aggregate operating state",
                                "Returns 1 if any input is running, 0 if all are off, or -1 otherwise."),
                        function("ReadMeasurement", "Read measurement",
                                "Reads a global measurement and emits NaN when the source cannot be read.",
                                List.of(BduiWidgetIds.FUNC_ENV, BduiWidgetIds.FUNC_OUTPUT_DATA),
                                "SourceStorage", "SourceDataId", "PromLabel_*"),
                        function("EvaluateWorkingRange", "Evaluate working range",
                                "Select the measurement first and the operating state second. "
                                        + "Returns -2 for no data, -1 when off, 0 in range, or 1 outside the range.",
                                WIDGETS, "DataId", "MetricName", "Min", "MinOperator", "Max",
                                "MaxAgeSeconds", "PromLabel_*"),
                        function("EvaluateWorkingRangeSeverity", "Evaluate working range severity",
                                "Select the measurement first and the operating state second. Returns 2 for no data or "
                                        + "an out-of-range value, 1 within the warning margin, and 0 otherwise. "
                                        + "Omit Min for an upper-bound-only check. WarningMarginPercent requires both bounds.",
                                WIDGETS, "DataId", "MetricName", "Min", "MinOperator", "Max",
                                "MaxAgeSeconds", "WarningMarginPercent", "PromLabel_*")))
                .build();
    }

    private static RoutineFunctionDescriptor operatingFunction(String id, String name, String description) {
        return function(id, name, description, WIDGETS, "DataId", "MetricName", "PromLabel_*");
    }

    private static RoutineFunctionDescriptor function(String id, String name, String description,
                                                      List<String> widgets, String... argumentIds) {
        return RoutineFunctionDescriptor.newBuilder()
                .functionId(id)
                .displayName(name)
                .description(description)
                .bduiWidgetIds(widgets)
                .argumentIds(List.of(argumentIds))
                .build();
    }
}
