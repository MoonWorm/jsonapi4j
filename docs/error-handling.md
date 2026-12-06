---
title: "Error Handling"
permalink: /error-handling/
---

JsonApi4j automatically converts exceptions into [JSON:API error responses](https://jsonapi.org/format/#errors). Every exception thrown during request processing is caught, mapped to an `ErrorsDoc`, and returned with the appropriate HTTP status code. No manual error formatting is needed.

## How It Works

When an exception is thrown during request processing:

1. The dispatcher servlet catches the exception
2. The `ErrorHandlerFactoriesRegistry` finds a matching `ErrorsDocSupplier` for the exception class
3. The supplier converts the exception into an `ErrorsDoc` (containing one or more `ErrorObject`s) and an HTTP status code
4. The servlet writes the JSON:API error response

If no handler matches the exact exception class, the registry searches all registered exception classes and selects the **most specific** ancestor (closest parent in the class hierarchy). If nothing matches, a generic 500 Internal Server Error is returned.

```
Exception thrown
    │
    ▼
ErrorHandlerFactoriesRegistry.getErrorResponseMapper(exception)
    │
    ├── Exact class match found? → Use that handler
    │
    ├── Ancestor match found? → Use the most specific ancestor handler
    │
    └── No match → 500 Internal Server Error
    │
    ▼
ErrorsDocSupplier.getErrorResponse(exception) → ErrorsDoc
ErrorsDocSupplier.getHttpStatus(exception) → HTTP status code
    │
    ▼
JSON:API error response written to client
```

4xx errors are logged at `WARN` level (client errors). 5xx errors are logged at `ERROR` level with full stack trace.

Each log line carries the `id` of every error object in the response, and the same ids are put in the logs under
`jsonapi4j.errorId` while the line is logged. When a client reports an error by its `id`, search the logs for it:

```
WARN  ErrorsDocResponseWriter - 404 code. Error id(s): a1b2c3d4-e5f6-7890-abcd-ef1234567890. Error message: ...
```

To get from that line to every other log line of the same request, include your tracing ids (e.g. Micrometer or
OpenTelemetry `traceId`) in the log pattern. The error line then carries both ids. The logging `MDC` is carried to
the threads that resolve relationships and includes, so their log lines carry the same ids.

## Error Response Structure

Every error response follows the [JSON:API error format](https://jsonapi.org/format/#error-objects). The response body is an `ErrorsDoc` containing a list of `ErrorObject`s:

```json
{
  "errors": [
    {
      "id": "a1b2c3d4-e5f6-7890-abcd-ef1234567890",
      "status": "400",
      "code": "VALUE_IS_ABSENT",
      "detail": "Field 'name' must not be null",
      "source": {
        "parameter": "name"
      }
    }
  ]
}
```

Each `ErrorObject` has the following fields:

| Field | Type | Description |
|-------|------|-------------|
| `id` | String | Unique identifier (UUID) for this error occurrence |
| `status` | String | HTTP status code as a string (e.g., `"404"`) |
| `code` | String | Application-specific error code (e.g., `"NOT_FOUND"`) |
| `detail` | String | Human-readable explanation of the error |
| `source` | Object | Points to the error source — contains `pointer`, `parameter`, or `header` |
| `title` | String | Short summary of the error (optional) |
| `links` | Object | Links related to the error (optional) |
| `meta` | Object | Additional metadata (optional) |

## Built-in Exception Handling

JsonApi4j registers one error handler factory by default.

### DefaultErrorHandlerFactory

Covers all framework-specific exceptions from the core and REST layers, as well as user-facing exceptions from the `pro.api4.jsonapi4j.exception` package. The registry matches the most specific exception class first — subclass handlers take priority over the `JsonApi4jException` catch-all.

| Exception | HTTP Status | Error Code | When It Occurs |
|-----------|------------|------------|----------------|
| `JsonApiRequestValidationException` | From exception | From exception | Single validation failure — produces one error object. Normally `400`; see [Answering with a different status](#answering-with-a-different-status) |
| `CompositeJsonApiRequestValidationException` | 400 | From errors | Multiple validation failures collected by `JsonApiRequestValidator` — produces multiple error objects in one response |
| `ResourceNotFoundException` | 404 | `NOT_FOUND` | Resource with the given ID does not exist |
| `JsonApi4jException` | From exception | From exception | Catch-all for exceptions that extend `JsonApi4jException` — uses the exception's own `httpStatus` and `errorCode` |
| `DataRetrievalException` | 502 | `BAD_GATEWAY` | Downstream service failed to return data |
| `MappingException` | 500 | `INTERNAL_SERVER_ERROR` | DTO-to-JSON:API object failure |
| `OperationNotFoundException` | 404 | `NOT_FOUND` | Requested operation is not implemented for this resource |

#### Collect-All-Errors Validation

When using `JsonApiRequestValidator.forRequest(request)`, the validator runs **all** configured validators (path, parameters, headers, body) and collects errors rather than stopping at the first failure. If multiple validators fail, the response contains all errors at once:

```json
{
  "errors": [
    {
      "id": "...",
      "status": "400",
      "code": "VALUE_IS_ABSENT",
      "detail": "value can't be null",
      "source": { "pointer": "/data/attributes" }
    },
    {
      "id": "...",
      "status": "400",
      "code": "INVALID_ENUM_VALUE",
      "detail": "'wrong' value is not allowed, available values: [countries]",
      "source": { "pointer": "/data/relationships/citizenships/data/0/type" }
    }
  ]
}
```

Each developer-provided validator lambda is atomic — if a lambda throws, the error is collected and the next validator runs. Errors within a single lambda are still fail-fast (e.g., a null check followed by a method call on the same value). This design prevents NPEs from interdependent checks while still collecting errors across independent validators.

#### Answering with a different status

Validation failures are `400` by default. A few are not: JSON:API requires `409 Conflict` when a request
body is aimed at the wrong collection, and `403 Forbidden` when a create request supplies its own `id` and
the server does not accept client-generated ids. `withHttpStatus` says so on the assertion itself:

```java
.withResourceTypeValidator(type -> type
        .isNotBlank()
        .withHttpStatus(HttpStatusCodes.SC_409_CONFLICT.getCode())
        .withErrorCode(DefaultErrorCodes.CONFLICT)
        .withDetail("resource type does not belong to this collection")
        .isEqualTo(request.getTargetResourceType().getType()))
```

Both built-in cases above are already enforced for you — this is how, and the same mechanism is available
to your own validators when a failure needs a status of its own, such as `409` for a duplicate.

**Such a failure is reported alone.** Collecting exists to tell a client everything that is wrong at once,
which works only while the errors share a status — a JSON:API document carries many error objects but one
HTTP status. A `409` merged into a batch of `400`s would have to be answered `400`, breaking the rule that
asked for `409` in the first place. So a failure carrying its own status short-circuits: it is returned by
itself, and anything collected before it is dropped.

The consequence is worth stating plainly. A request that is both aimed at the wrong collection *and* has
four malformed fields answers `409` describing only the first problem. The client fixes it, resubmits, and
then learns about the other four.

**The override applies to the assertion that follows it**, exactly like `withErrorCode` and `withDetail`,
and is cleared once that assertion has run. Order matters:

```java
type.isNotBlank().withHttpStatus(409).isEqualTo(expected);   // 409 on the equality check
type.withHttpStatus(409).isNotBlank().isEqualTo(expected);   // 409 on isNotBlank, then cleared
```


## Error Codes

Error codes are represented by the `ErrorCode` interface (single method: `toCode()`). The framework provides `DefaultErrorCodes` with 32 built-in codes organized by category:

**Request validation:** `GENERIC_REQUEST_ERROR`, `MISSING_REQUIRED_PARAMETER`, `MISSING_REQUIRED_HEADER`, `INVALID_ENUM_VALUE`, `VALUE_IS_ABSENT`, `VALUE_EMPTY`, `VALUE_TOO_SHORT`, `VALUE_TOO_LONG`, `VALUE_TOO_HIGH`, `VALUE_TOO_LOW`, `VALUE_INVALID_FORMAT`, `ARRAY_LENGTH_TOO_SHORT`, `ARRAY_LENGTH_TOO_LONG`, `CONFLICTING_PARAMETERS`, `INVALID_CURSOR`, `INVALID_LIMIT`, `INVALID_PAYLOAD`, `UNSUPPORTED_INCLUDE`

**HTTP/server:** `NOT_FOUND`, `METHOD_NOT_SUPPORTED`, `NOT_ACCEPTABLE`, `UNSUPPORTED_MEDIA_TYPE`, `CONFLICT`, `CLIENT_GENERATED_ID_NOT_SUPPORTED`, `BAD_GATEWAY`, `INTERNAL_SERVER_ERROR`, `SERVICE_UNAVAILABLE`, `MAX_AMOUNT_OF_RESOURCES`

**Authentication/authorization:** `UNAUTHORIZED`, `ACCESS_TOKEN_REVOKED`, `ACCESS_TOKEN_EXPIRED`, `FORBIDDEN`, `INSUFFICIENT_SCOPES`, `INSUFFICIENT_ENTITLEMENTS`

You can define your own error codes by implementing `ErrorCode`:

```java
public enum MyErrorCodes implements ErrorCode {

    DUPLICATE_EMAIL,
    ACCOUNT_SUSPENDED,
    QUOTA_EXCEEDED;

    @Override
    public String toCode() {
        return name();
    }
}
```

## Custom Error Handlers

To handle your own exceptions, implement `ErrorHandlerFactory` and register it as a bean. The framework auto-discovers custom factories and adds them to the registry alongside the built-in ones. The error-handling API — `ErrorHandlerFactory`, `ErrorsDocSupplier`, `ErrorHandlerFactoriesRegistry`, `JsonApi4jErrorHandlerFactoriesRegistry` and the `ErrorsDocFactory` helpers — lives in `pro.api4.jsonapi4j.errorhandling`, with `DefaultErrorHandlerFactory` in `pro.api4.jsonapi4j.errorhandling.impl` (module `jsonapi4j-base`).

### 1. Define Your Exception

```java
public class DuplicateEmailException extends RuntimeException {

    private final String email;

    public DuplicateEmailException(String email) {
        super("Email already registered: " + email);
        this.email = email;
    }

    public String getEmail() {
        return email;
    }
}
```

### 2. Create an ErrorHandlerFactory

```java
public class MyErrorHandlerFactory implements ErrorHandlerFactory {

    @Override
    public Map<Class<? extends Throwable>, ErrorsDocSupplier<?>> getErrorResponseMappers() {
        return Map.of(
            DuplicateEmailException.class, new ErrorsDocSupplier<DuplicateEmailException>() {
                @Override
                public ErrorsDoc getErrorResponse(DuplicateEmailException ex) {
                    return ErrorsDocFactory.conflictErrorsDoc(
                        "Email " + ex.getEmail() + " is already registered"
                    );
                }

                @Override
                public int getHttpStatus(DuplicateEmailException ex) {
                    return 409;
                }
            }
        );
    }
}
```

`ErrorsDocFactory` provides convenience methods for common HTTP statuses: `badRequestErrorsDoc()`, `resourceNotFoundErrorsDoc()`, `conflictErrorsDoc()`, `badGatewayErrorsDoc()`, `internalServerErrorsDoc()`, `unsupportedMediaTypeErrorsDoc()`, `notAcceptableErrorsDoc()`, `methodNotSupportedErrorsDoc()`, and the generic `genericErrorsDoc(status, code, detail)`.

### 3. Register It

<div class="tabs" markdown="0">
  <div class="tab-buttons">
    <button class="tab-btn active" data-tab="err-springboot">Spring Boot</button>
    <button class="tab-btn" data-tab="err-quarkus">Quarkus</button>
    <button class="tab-btn" data-tab="err-servlet">Servlet API</button>
  </div>
  <div id="err-springboot" class="tab-panel active">
    <p>Define the factory as a Spring bean. The framework auto-discovers all <code>ErrorHandlerFactory</code> beans via <code>ObjectProvider</code>.</p>
    <div class="language-java highlighter-rouge"><div class="highlight"><pre class="highlight"><code><span class="nd">@Configuration</span>
<span class="kd">public</span> <span class="kd">class</span> <span class="nc">ErrorConfig</span> <span class="o">{</span>

    <span class="nd">@Bean</span>
    <span class="kd">public</span> <span class="nc">ErrorHandlerFactory</span> <span class="nf">myErrorHandlerFactory</span><span class="o">()</span> <span class="o">{</span>
        <span class="k">return</span> <span class="k">new</span> <span class="nc">MyErrorHandlerFactory</span><span class="o">();</span>
    <span class="o">}</span>
<span class="o">}</span></code></pre></div></div>
  </div>
  <div id="err-quarkus" class="tab-panel">
    <p>Provide the factory as a CDI bean. The framework discovers all <code>ErrorHandlerFactory</code> instances via <code>Instance&lt;ErrorHandlerFactory&gt;</code>.</p>
    <div class="language-java highlighter-rouge"><div class="highlight"><pre class="highlight"><code><span class="kd">public</span> <span class="kd">class</span> <span class="nc">ErrorConfig</span> <span class="o">{</span>

    <span class="nd">@Produces</span>
    <span class="nd">@Singleton</span>
    <span class="kd">public</span> <span class="nc">ErrorHandlerFactory</span> <span class="nf">myErrorHandlerFactory</span><span class="o">()</span> <span class="o">{</span>
        <span class="k">return</span> <span class="k">new</span> <span class="nc">MyErrorHandlerFactory</span><span class="o">();</span>
    <span class="o">}</span>
<span class="o">}</span></code></pre></div></div>
  </div>
  <div id="err-servlet" class="tab-panel">
    <p>Register the factory on the <code>ErrorHandlerFactoriesRegistry</code> before the framework initializes, or set it as a <code>ServletContext</code> attribute.</p>
    <div class="language-java highlighter-rouge"><div class="highlight"><pre class="highlight"><code><span class="nc">ErrorHandlerFactoriesRegistry</span> <span class="n">registry</span> <span class="o">=</span> <span class="k">new</span> <span class="nc">JsonApi4jErrorHandlerFactoriesRegistry</span><span class="o">();</span>
<span class="n">registry</span><span class="o">.</span><span class="na">registerAll</span><span class="o">(</span><span class="k">new</span> <span class="nc">DefaultErrorHandlerFactory</span><span class="o">());</span>
<span class="n">registry</span><span class="o">.</span><span class="na">registerAll</span><span class="o">(</span><span class="k">new</span> <span class="nc">MyErrorHandlerFactory</span><span class="o">());</span>
<span class="n">servletContext</span><span class="o">.</span><span class="na">setAttribute</span><span class="o">(</span>
    <span class="nc">JsonApi4jServletContainerInitializer</span><span class="o">.</span><span class="na">ERROR_HANDLER_FACTORIES_REGISTRY_ATT_NAME</span><span class="o">,</span>
    <span class="n">registry</span>
<span class="o">);</span></code></pre></div></div>
  </div>
</div>

Custom factories are registered **after** the built-in ones. If you register a handler for an exception class that already has a built-in handler, your handler replaces it.

Plugins contribute handlers for their own exceptions through `JsonApi4jPlugin#errorHandlerFactory()` — the [Compound Documents plugin](/compound-docs-plugin/#error-handling), for example. They are added when `JsonApi4j` is built and never replace a mapping the registry already has, so the built-in handlers and your own always take precedence: map a plugin's exception yourself to change how it is answered. When no exact match exists, the registry selects the most specific registered ancestor — so a custom handler for a parent exception class won't shadow a more specific built-in handler (or vice versa).

## Throwing Errors from Operations

The simplest way to return an error from your operation code is to throw a `JsonApi4jException` with the appropriate status, code, and detail:

```java
@Override
public UserDto readById(JsonApiRequest request) {
    UserDto user = userDb.findById(request.getResourceId());
    if (user == null) {
        throw new ResourceNotFoundException(
            "users", request.getResourceId()
        );
    }
    if (user.isSuspended()) {
        throw new JsonApi4jException(
            403, MyErrorCodes.ACCOUNT_SUSPENDED,
            "Account " + request.getResourceId() + " is suspended"
        );
    }
    return user;
}
```

For validation errors, use `JsonApiRequestValidator.forRequest(request)` with the fluent assertion API. The builder handles error sources automatically for path, parameter, and body field validators:

```java
@Override
public void validate(JsonApiRequest request) {
    forRequest(request)
            .parameters(params -> params
                    .withFilterValidator("region", regions ->
                            regions.ifPresent().allSatisfy(region ->
                                    Validate.assertThat(region).isOneOf(SUPPORTED_REGIONS))))
            .validate();
}
```

You can also throw `JsonApiRequestValidationException` directly with an error code, detail message, and optionally an error source. If you don't need a specific error code, use the single-argument constructor — it defaults to `GENERIC_REQUEST_ERROR`:

```java
throw new JsonApiRequestValidationException("name must not be blank");
```

For situations where a resource is not found — either throw `ResourceNotFoundException` directly or use the `exists(predicate)` assertion which throws it automatically when the predicate fails:

```java
// Standalone
assertThat(request.getResourceId()).exists(id -> userDb.readById(id) != null);

// Inside a body validator
.withResourceIdValidator(id -> id.exists(resourceId -> userDb.readById(resourceId) != null))
```

## Exception Hierarchy

```
RuntimeException
│
├── JsonApi4jException (httpStatus, errorCode, detail)        — user-facing
│   ├── JsonApiRequestValidationException (+ source)          — 400 (single error)
│   │   ├── InvalidCursorException                            — 400 INVALID_CURSOR
│   │   ├── InvalidLimitException                             — 400 INVALID_LIMIT
│   │   └── InvalidPayloadException                           — 400 INVALID_PAYLOAD
│   ├── UnsupportedIncludeException                           — 400 UNSUPPORTED_INCLUDE (one error per path, meta.path)
│   ├── ResourceNotFoundException                             — 404 NOT_FOUND
│   ├── MethodNotSupportedException                           — 405 METHOD_NOT_SUPPORTED
│   ├── NotAcceptableException                                — 406 NOT_ACCEPTABLE
│   └── UnsupportedMediaTypeException                         — 415 UNSUPPORTED_MEDIA_TYPE
│
├── CompositeJsonApiRequestValidationException                — 400 (multiple errors)
│   └── (collected by JsonApiRequestValidator)
│
├── DataRetrievalException                                    — framework-internal
│   └── (caught and mapped to 502 BAD_GATEWAY)
├── MappingException                                          — 500 INTERNAL_SERVER_ERROR
└── OperationNotFoundException                                — 404 NOT_FOUND
```

**User-facing exceptions** (extend `JsonApi4jException`) are designed to be thrown from your operation code. They carry their own HTTP status and error code, so the framework converts them into proper JSON:API error responses automatically.

**Framework-internal exceptions** (`DataRetrievalException`, `MappingException`, `OperationNotFoundException`) are thrown by the framework itself and handled by `DefaultErrorHandlerFactory` with dedicated handlers. You generally don't throw these directly, except `DataRetrievalException` when a downstream service call fails.
