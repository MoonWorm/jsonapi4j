package pro.api4.jsonapi4j.instrumentation.payload;

import pro.api4.jsonapi4j.operation.OperationMeta;

/**
 * The application's own operation call - {@code readById}, {@code readPage}, {@code create}, {@code readMany} and
 * the like - and nothing around it. Usually where the time of a request goes, as that is where the data source is
 * reached.
 *
 * @param operationMeta the operation being called, {@code null} when a processor is used without one
 */
public record DataRetrievalObservationPayload(OperationMeta operationMeta) {
}
