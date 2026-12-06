# jsonapi4j-otel-plugin

OpenTelemetry plugin. Records each stage of JSON:API request processing as a span and a duration histogram:
operations, data retrieval, relationships, includes and, optionally, plugin phases. It keeps relationships and
include fetches in the request's trace. Depends on the OpenTelemetry API only. Your application's SDK or agent decides
where the data goes.

## Usage

```xml
<dependency>
  <groupId>pro.api4</groupId>
  <artifactId>jsonapi4j-otel-plugin</artifactId>
  <version>${jsonapi4j.version}</version>
</dependency>
```

See [OpenTelemetry plugin docs](https://api4.pro/opentelemetry-plugin/) for details.
