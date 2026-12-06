---
title: "OpenTelemetry Plugin"
permalink: /opentelemetry-plugin/
---

The OpenTelemetry plugin traces and measures each stage of JSON:API request processing. Its spans join the trace
your HTTP server instrumentation already starts, so a slow request shows where the time went: in your operation, in
one relationship, in an include fetch, or in a plugin.

To enable the plugin, add the following dependency:

```xml
<dependency>
  <groupId>pro.api4</groupId>
  <artifactId>jsonapi4j-otel-plugin</artifactId>
  <version>${jsonapi4j.version}</version>
</dependency>
```

The plugin only uses the OpenTelemetry **API**. Exporting what it records (OTLP, Jaeger, Prometheus and so on) is up
to your application's OpenTelemetry setup:

| Stack | Where the plugin gets `OpenTelemetry` from |
|-------|--------------------------------------------|
| Spring Boot | The application's `OpenTelemetry` bean when there is one, `GlobalOpenTelemetry` otherwise. Registered automatically. |
| Quarkus | The `OpenTelemetry` bean of `quarkus-opentelemetry` when present, `GlobalOpenTelemetry` otherwise. Registered automatically. |
| Servlet API | Whatever you pass in: `new JsonApiOtelPlugin(GlobalOpenTelemetry.get(), DefaultOtelProperties.toOtelProperties(raw))`. |

With the [OpenTelemetry Java agent](https://opentelemetry.io/docs/zero-code/java/agent/), `GlobalOpenTelemetry` is the
agent's instance, so the plugin needs no further setup. Without any SDK, the API is a no-op, and recording costs
next to nothing.

### What Is Recorded

Every stage becomes an `INTERNAL` span, nested like this for `GET /users/1?include=relatives,placeOfBirth`:

<div class="mermaid">
flowchart LR
    http["HTTP server span<br/>(your instrumentation)"] --> op["READ_RESOURCE_BY_ID users"]
    op --> dr["data retrieval users"]
    op --> rel1["relationship users.relatives"]
    op --> rel2["relationship users.placeOfBirth"]
    rel1 --> dr2["data retrieval users.relatives"]
    rel2 --> dr3["data retrieval users.placeOfBirth"]
    http --> inc["includes"]
    inc --> f1["include fetch users<br/>(in-process)"]
    inc --> f2["include fetch countries<br/>(over HTTP)"]
    f1 --> op2["READ_MULTIPLE_RESOURCES users"]
    op2 --> dr4["data retrieval users"]
    f2 --> req["GET countries<br/>(CLIENT span)"]
</div>

Relationships and include fetches run in parallel on the framework's executor. The plugin carries the trace context
onto those threads, so they stay in the request's trace. The framework also carries the logging `MDC` there, so log
lines written while resolving relationships keep their trace ids. Each HTTP request made for an include is a `CLIENT`
span of its own, and its `traceparent` header carries that span's context, so the downstream service's trace continues
right under it. A fetch served in-process shows the operation it executes nested under it instead.

![A request with includes traced in Jaeger](/assets/images/otel/jaeger-include-trace.png "A request with includes traced in Jaeger")

*`GET /users?filter[id]=1,4&include=citizenships,placeOfBirth,relatives` in Jaeger, with `pluginPhasesEnabled` on: the
operation, each plugin visiting each phase, the data retrieval, and the `citizenships` relationship resolving with
phases of its own. The HTTP server span comes from the OpenTelemetry Java agent.*

Each stage's duration is also recorded in a histogram, in seconds. The histograms advise bucket boundaries from
0.5 ms to 10 s - stages often finish well under a millisecond - which an SDK view of your own still overrides:

| Metric | Attributes |
|--------|------------|
| `jsonapi4j.operation.duration` | `jsonapi4j.operation.type`, `jsonapi4j.resource.type`, and `jsonapi4j.relationship.name` for relationship operations |
| `jsonapi4j.data_retrieval.duration` | same as the operation |
| `jsonapi4j.relationship.duration` | the parent operation's, plus `jsonapi4j.relationship.name`, `jsonapi4j.relationship.batch` |
| `jsonapi4j.include.fetch.duration` | `jsonapi4j.include.resource_type`, `jsonapi4j.include.transport` (`HTTP` or `IN_PROCESS`) |
| `jsonapi4j.includes.duration` | none |
| `jsonapi4j.outgoing_request.duration` | `http.request.method`, `jsonapi4j.include.resource_type` |
| `jsonapi4j.plugin.phase.duration` | the operation's, plus `jsonapi4j.plugin.name`, `jsonapi4j.plugin.phase` |

![Operations per second in Grafana](/assets/images/otel/grafana-operations-rate.png "Operations per second in Grafana")

*Operations per second by operation and resource type, under varying load, in Grafana:*
`sum by (jsonapi4j_operation_type, jsonapi4j_resource_type) (rate(jsonapi4j_operation_duration_seconds_count[1m]))`

A failed stage adds `error.type` (the exception class) to both its span and its metric, and marks the span as an
error. So does an HTTP request answered with a status of 400 or above, with the status code as `error.type`; its span
also carries `http.response.status_code` and `url.full`. Metric attributes only take values from your domain (resource
types, relationship names, plugin names), so the number of time series stays bounded. Values that vary per request,
such as the include paths or how many ids a fetch requested, go on the spans only.

![A failed operation traced in Jaeger](/assets/images/otel/jaeger-error-trace.png "A failed operation traced in Jaeger")

*`GET /users/999`: the operation and its data retrieval are marked as errors, with `error.type` and the exception
recorded as a span event. The HTTP server span answers `404` without being an error itself - a client error, by
OpenTelemetry's conventions.*

**Plugin phases are off by default.** When `pluginPhasesEnabled` is on, each plugin that visits each phase gets its own
span: access control evaluation, sparse fieldsets, your own plugins. Each plugin visits up to four phases per
operation, and again for every relationship and in-process include fetch, so a request with a few includes can record
over a hundred spans. Turn this on when you suspect a plugin is slow, not as a default.

### Available Properties

| Property name                          | Default value | Description                                             |
|----------------------------------------|---------------|---------------------------------------------------------|
| `jsonapi4j.otel.enabled`               | `true`        | Enables/disables the OpenTelemetry plugin               |
| `jsonapi4j.otel.tracesEnabled`         | `true`        | Records stages as spans                                 |
| `jsonapi4j.otel.metricsEnabled`        | `true`        | Records stage durations as histograms                   |
| `jsonapi4j.otel.pluginPhasesEnabled`   | `false`       | Also records each plugin visiting each phase            |

### Other Backends

The plugin is built on the framework's instrumentation hook, which any plugin can implement. To feed Micrometer, a
logging format of your own, or another tracer, see
[Writing a Custom Plugin](/writing-a-custom-plugin/#observing-request-processing).
