package pro.api4.jsonapi4j.instrumentation.payload;

import pro.api4.jsonapi4j.operation.OperationMeta;
import pro.api4.jsonapi4j.plugin.VisitorPhase;

/**
 * One plugin visiting one phase of the pipeline - the time access control evaluation, sparse fieldsets or a custom
 * plugin adds to a request.
 *
 * @param operationMeta the operation being processed
 * @param pluginName    the visiting plugin
 * @param phase         the phase it visits
 */
public record PluginPhaseObservationPayload(OperationMeta operationMeta,
                                            String pluginName,
                                            VisitorPhase phase) {
}
