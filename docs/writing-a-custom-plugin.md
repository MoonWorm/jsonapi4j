---
title: "Writing a Custom Plugin"
permalink: /writing-a-custom-plugin/
---

This guide walks through building a custom JsonApi4j plugin from scratch. By the end, you'll have a working **Field Masking Plugin** that redacts sensitive attributes (emails, phone numbers) in API responses based on a custom annotation.

The finished plugin will:
1. Define a `@Masked` annotation to mark sensitive fields
2. Extract annotation metadata at registration time
3. Hook into the response pipeline to mask values before they reach the client

## Step 1: Define the Annotation

Create a custom annotation that marks which attribute fields should be masked:

```java
@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Masked {

    /**
     * Number of characters to keep visible at the start.
     * For example, 3 would turn "john@example.com" into "joh***".
     */
    int keepFirst() default 0;

    /**
     * Number of characters to keep visible at the end.
     * For example, 4 would turn "john@example.com" into "***e.com".
     * Combine with keepFirst: "joh***com".
     */
    int keepLast() default 0;
}
```

Apply it to your attributes class:

```java
@Data
public class UserAttributes {

    private String firstName;
    private String lastName;

    @Masked(keepFirst = 3, keepLast = 0)
    private String email;

    @Masked(keepFirst = 0, keepLast = 4)
    private String phone;
}
```

With this configuration, `john@example.com` becomes `joh***` and `+1-555-123-4567` becomes `***4567`.

## Step 2: Create the Plugin Info Model

The plugin needs to store which fields are masked and how. Create a simple model that holds this metadata per resource:

```java
@Data
public class MaskedFieldInfo {

    private final String fieldName;
    private final int keepFirst;
    private final int keepLast;
}
```

## Step 3: Implement `JsonApi4jPlugin`

The plugin class is the entry point. It tells the framework:
- What metadata to extract at registration time (`extractPluginInfoFromResource`)
- Which pipeline stages to hook into (visitor methods)

```java
public class FieldMaskingPlugin implements JsonApi4jPlugin {

    @Override
    public String pluginName() {
        return "field-masking";
    }

    @Override
    public int precedence() {
        // Run after most plugins but before response serialization
        return LOW_PRECEDENCE;
    }

    @Override
    public Object extractPluginInfoFromResource(Resource<?> resource) {
        // Find the attributes class by inspecting the resolveAttributes method
        Class<?> attributesClass = Arrays.stream(resource.getClass().getMethods())
            .filter(m -> m.getName().equals(Resource.RESOLVE_ATTRIBUTES_METHOD_NAME) && !m.isBridge())
            .map(Method::getReturnType)
            .findFirst()
            .orElse(null);
        if (attributesClass == null) {
            return null;
        }
        List<MaskedFieldInfo> maskedFields = new ArrayList<>();
        for (Field field : attributesClass.getDeclaredFields()) {
            Masked masked = field.getAnnotation(Masked.class);
            if (masked != null) {
                maskedFields.add(new MaskedFieldInfo(
                    field.getName(), masked.keepFirst(), masked.keepLast()
                ));
            }
        }
        return maskedFields.isEmpty() ? null : maskedFields;
    }

    @Override
    public SingleResourceVisitors singleResourceVisitors() {
        return new FieldMaskingSingleResourceVisitors();
    }

    @Override
    public MultipleResourcesVisitors multipleResourcesVisitors() {
        return new FieldMaskingMultipleResourcesVisitors();
    }
}
```

**Key points:**
- `extractPluginInfoFromResource()` runs once at startup for each registered resource. It scans the attributes class for `@Masked` fields and returns a list of `MaskedFieldInfo`. This metadata is later available in visitors via `ctx.getPluginInfo().getResourcePluginInfo()`.
- The `!m.isBridge()` filter matters: `resolveAttributes` overrides a generic interface method, so the compiler also generates a bridge method returning `Object`. Picking that one would find no `@Masked` fields.
- `singleResourceVisitors()` and `multipleResourcesVisitors()` return visitor implementations that handle the actual masking.

## Step 4: Implement the Visitors

Visitors hook into the [request processing pipeline](/request-processing-pipeline/). For masking, we use `RelationshipsPostRetrievalPhase` — the last stage before the response is serialized. At this point, the full JSON:API document is assembled and we can modify attribute values.

### Single Resource Visitor

Handles `GET /users/{id}` responses:

```java
class FieldMaskingSingleResourceVisitors implements SingleResourceVisitors {

    @Override
    public <REQUEST, DATA_SOURCE_DTO, ATTRIBUTES>
    RelationshipsPostRetrievalPhase<?> onRelationshipsPostRetrieval(
            SingleResourceVisitorContext<REQUEST, DATA_SOURCE_DTO, ATTRIBUTES> ctx) {

        if (ctx.getDoc() != null && ctx.getDoc().getData() != null) {
            maskAttributes(ctx.getDoc().getData().getAttributes(), ctx.getPluginInfo());
        }
        return RelationshipsPostRetrievalPhase.doNothing();
    }

    @SuppressWarnings("unchecked")
    static void maskAttributes(Object attributes, JsonApiPluginInfo pluginInfo) {
        List<MaskedFieldInfo> maskedFields =
                (List<MaskedFieldInfo>) pluginInfo.getResourcePluginInfo();
        if (maskedFields == null || attributes == null) {
            return;
        }
        for (MaskedFieldInfo info : maskedFields) {
            if (!ReflectionUtils.fieldPathExists(attributes, info.getFieldName())) {
                continue;
            }
            Object value = ReflectionUtils.getFieldValueThrowing(attributes, info.getFieldName());
            if (value instanceof String str) {
                ReflectionUtils.setFieldPathValueSilent(attributes, info.getFieldName(),
                    mask(str, info.getKeepFirst(), info.getKeepLast()));
            }
        }
    }

    private static String mask(String value, int keepFirst, int keepLast) {
        if (value.length() <= keepFirst + keepLast) {
            return value;
        }
        String prefix = value.substring(0, keepFirst);
        String suffix = keepLast > 0 ? value.substring(value.length() - keepLast) : "";
        return prefix + "***" + suffix;
    }
}
```

### Multiple Resources Visitor

Handles `GET /users` responses — applies the same masking to every resource in the list:

```java
class FieldMaskingMultipleResourcesVisitors implements MultipleResourcesVisitors {

    @Override
    public <REQUEST, DATA_SOURCE_DTO, ATTRIBUTES>
    RelationshipsPostRetrievalPhase<?> onRelationshipsPostRetrieval(
            MultipleResourcesVisitorContext<REQUEST, DATA_SOURCE_DTO, ATTRIBUTES> ctx) {

        if (ctx.getDoc() != null && ctx.getDoc().getData() != null) {
            ctx.getDoc().getData().forEach(resourceObject ->
                FieldMaskingSingleResourceVisitors.maskAttributes(
                    resourceObject.getAttributes(), ctx.getPluginInfo()
                )
            );
        }
        return RelationshipsPostRetrievalPhase.doNothing();
    }
}
```

## Step 5: Register the Plugin

<div class="tabs" markdown="0">
  <div class="tab-buttons">
    <button class="tab-btn active" data-tab="plug-springboot">Spring Boot</button>
    <button class="tab-btn" data-tab="plug-quarkus">Quarkus</button>
    <button class="tab-btn" data-tab="plug-servlet">Servlet API</button>
  </div>
  <div id="plug-springboot" class="tab-panel active">
    <p>Register the plugin as a Spring bean. The framework auto-discovers all <code>JsonApi4jPlugin</code> beans.</p>
    <div class="language-java highlighter-rouge"><div class="highlight"><pre class="highlight"><code><span class="nd">@Configuration</span>
<span class="kd">public</span> <span class="kd">class</span> <span class="nc">PluginConfig</span> <span class="o">{</span>

    <span class="nd">@Bean</span>
    <span class="kd">public</span> <span class="nc">JsonApi4jPlugin</span> <span class="nf">fieldMaskingPlugin</span><span class="o">()</span> <span class="o">{</span>
        <span class="k">return</span> <span class="k">new</span> <span class="nc">FieldMaskingPlugin</span><span class="o">();</span>
    <span class="o">}</span>
<span class="o">}</span></code></pre></div></div>
  </div>
  <div id="plug-quarkus" class="tab-panel">
    <p>Provide the plugin as a CDI bean.</p>
    <div class="language-java highlighter-rouge"><div class="highlight"><pre class="highlight"><code><span class="kd">public</span> <span class="kd">class</span> <span class="nc">PluginConfig</span> <span class="o">{</span>

    <span class="nd">@Produces</span>
    <span class="nd">@Singleton</span>
    <span class="kd">public</span> <span class="nc">JsonApi4jPlugin</span> <span class="nf">fieldMaskingPlugin</span><span class="o">()</span> <span class="o">{</span>
        <span class="k">return</span> <span class="k">new</span> <span class="nc">FieldMaskingPlugin</span><span class="o">();</span>
    <span class="o">}</span>
<span class="o">}</span></code></pre></div></div>
  </div>
  <div id="plug-servlet" class="tab-panel">
    <p>Build a <code>PluginRegistry</code> and pass the same registry to the <code>DomainRegistry</code> and <code>OperationsRegistry</code> builders — plugin metadata is extracted while those registries are built. Then publish the registries from a <code>ServletContextListener</code>, as shown in <a href="/deployment/#deploying-as-a-war">Deployment</a>.</p>
    <div class="language-java highlighter-rouge"><div class="highlight"><pre class="highlight"><code><span class="nc">PluginRegistry</span> <span class="n">plugins</span> <span class="o">=</span> <span class="nc">PluginRegistry</span><span class="o">.</span><span class="na">builder</span><span class="o">()</span>
    <span class="o">.</span><span class="na">register</span><span class="o">(</span><span class="k">new</span> <span class="nc">FieldMaskingPlugin</span><span class="o">())</span>
    <span class="o">.</span><span class="na">build</span><span class="o">();</span>

<span class="nc">DomainRegistry</span> <span class="n">domainRegistry</span> <span class="o">=</span> <span class="nc">DomainRegistry</span><span class="o">.</span><span class="na">builder</span><span class="o">(</span><span class="n">plugins</span><span class="o">)</span>
    <span class="o">.</span><span class="na">resource</span><span class="o">(</span><span class="k">new</span> <span class="nc">UserResource</span><span class="o">())</span>
    <span class="o">.</span><span class="na">build</span><span class="o">();</span>

<span class="nc">OperationsRegistry</span> <span class="n">operationsRegistry</span> <span class="o">=</span> <span class="nc">OperationsRegistry</span><span class="o">.</span><span class="na">builder</span><span class="o">(</span><span class="n">plugins</span><span class="o">)</span>
    <span class="o">.</span><span class="na">operations</span><span class="o">(</span><span class="k">new</span> <span class="nc">UserOperations</span><span class="o">())</span>
    <span class="o">.</span><span class="na">build</span><span class="o">();</span>

<span class="n">servletContext</span><span class="o">.</span><span class="na">setAttribute</span><span class="o">(</span><span class="no">PLUGIN_REGISTRY_ATT_NAME</span><span class="o">,</span> <span class="n">plugins</span><span class="o">);</span>
<span class="n">servletContext</span><span class="o">.</span><span class="na">setAttribute</span><span class="o">(</span><span class="no">DOMAIN_REGISTRY_ATT_NAME</span><span class="o">,</span> <span class="n">domainRegistry</span><span class="o">);</span>
<span class="n">servletContext</span><span class="o">.</span><span class="na">setAttribute</span><span class="o">(</span><span class="no">OPERATION_REGISTRY_ATT_NAME</span><span class="o">,</span> <span class="n">operationsRegistry</span><span class="o">);</span></code></pre></div></div>
  </div>
</div>

## Result

With the plugin registered, API responses automatically mask annotated fields:

```json
{
  "data": {
    "type": "users",
    "id": "1",
    "attributes": {
      "firstName": "John",
      "lastName": "Doe",
      "email": "joh***",
      "phone": "***4567"
    }
  }
}
```

No changes to your operations, resources, or domain model — just the annotation and the plugin.

## Giving the Plugin Configuration

A plugin that reads settings implements `PluginProperties`, which names the `jsonapi4j.*` subtree it owns:

```java
public interface FieldMaskingProperties extends PluginProperties {

    String FM_PROPERTY = "fm";
    String MASK_CHARACTER_PROPERTY = "maskCharacter";

    @Override
    default String section() {
        return FM_PROPERTY;      // binds jsonapi4j.fm.*
    }

    default boolean enabled() {
        return true;
    }

    default String maskCharacter() {
        return "*";
    }

}
```

Return it from the plugin's `configProperties()`. Two things follow automatically: the effective values show up in
the [`config` meta resource](/meta-api/), and the section takes part in [startup
validation](/configuration/#startup-validation).

To validate it, override `validate()` and build a result with the shared vocabulary — `requireNotBlank`,
`requirePositive`, `requireHttpUrl`, `requireOneOfIgnoringCase`, `requireServletPath`:

```java
@Override
default PropertiesValidationResult validate() {
    if (!enabled()) {
        return PropertiesValidationResult.empty();   // parked config never breaks a boot
    }
    return PropertiesValidationResult.builder()
            .requireNotBlank(propertyPath(MASK_CHARACTER_PROPERTY), maskCharacter())
            .build();
}
```

`propertyPath(...)` prefixes your section, so the error points at `jsonapi4j.fm.maskCharacter` — the exact key the
user wrote. A misconfigured plugin fails the boot with every error in the section at once.

If a setting has to agree with the root configuration, override `validateAgainst(JsonApi4jProperties)` instead;
it receives the effective `jsonapi4j.rootPath`, validation limits and meta settings.

## Observing Request Processing

Visitors take part in a request. A plugin that only needs to *watch* it, to trace, measure or log it, returns a
`JsonApi4jInstrumentation` from `instrumentation()` instead. The framework calls a `begin*` method as each stage
starts and closes the returned `StageObservation` as the stage ends, also when the stage throws. In that case it
reports the error to the observation first.

| Stage | Covers |
|-------|--------|
| `beginOperation` | the whole operation, validation included |
| `beginDataRetrieval` | only your operation's call (`readById`, `readPage`, `create`, ...) |
| `beginRelationship` | resolving one relationship, on an executor thread |
| `beginPluginPhase` | one plugin visiting one phase |
| `beginIncludes` / `beginIncludeFetch` | resolving includes, and each fetch made for them |
| `beginOutgoingRequest` | one HTTP request to another service, made for a fetch; its `headers()` are still open to additions |

A stage is begun and closed on the same thread, so an observation may make something current for its duration, the
way a span does. To keep that state on the threads that resolve relationships and includes, implement
`captureForAnotherThread()`. To pass it to services the framework calls over HTTP, set headers on the stage in
`beginOutgoingRequest`. Headers the framework controls itself, such as `Accept` or `Host`, are ignored with a warning.

For example, to log every data retrieval slower than 500 ms:

```java
@Override
public JsonApi4jInstrumentation instrumentation() {
    return new JsonApi4jInstrumentation() {
        @Override
        public StageObservation beginDataRetrieval(DataRetrievalObservationPayload payload) {
            long startedAt = System.nanoTime();
            return new StageObservation() {
                @Override
                public void close() {
                    long ms = (System.nanoTime() - startedAt) / 1_000_000;
                    if (ms > 500) {
                        log.warn("Slow {}: {} ms", payload.operationMeta().getOperationType(), ms);
                    }
                }
            };
        }
    };
}
```

An instrumentation must be thread-safe and must not throw. A failure is logged and ignored, never allowed to fail the
request. When no enabled plugin contributes an instrumentation, the framework skips all of this, so it adds no cost.

## The Plugin Registry

Registered plugins are assembled into a `PluginRegistry`, reachable from the framework instance as
`jsonApi4j.getPluginRegistry()`:

| Method | Use |
|--------|-----|
| `getAllPlugins()` | every plugin, enabled or not — introspection and reporting |
| `getActivePlugins()` | enabled only, in the order they run — precedence, then plugin name |
| `isActivePlugin(name)` | react to a *peer* plugin without depending on it (matched by name, as the OpenAPI plugin does for sparse fieldsets) |
| `configOf(SomeProperties.class)` | another plugin's bound configuration, by type |

Two rules the registry enforces at startup: **plugin names must be unique** (the name keys the metadata your
plugin extracts, and the id of its `plugins` meta resource) and **config sections must be unique**.

## Recap

| Step | What You Implement | Purpose |
|------|-------------------|---------|
| Annotation | `@Masked` | Declarative configuration on attribute fields |
| Plugin info model | `MaskedFieldInfo` | Carries annotation metadata through the pipeline |
| Plugin class | `FieldMaskingPlugin` | Entry point — extracts metadata and provides visitors |
| Visitors | `SingleResourceVisitors`, `MultipleResourcesVisitors` | Hooks into the pipeline to transform the response |
| Registration | Spring `@Bean` / Quarkus `@Produces` / `PluginRegistry` | Makes the framework aware of your plugin |
| Configuration *(optional)* | `PluginProperties` + `validate()` | Binds `jsonapi4j.<section>.*`, publishes it to the `config` meta resource, and validates it at startup |
| Instrumentation *(optional)* | `JsonApi4jInstrumentation` | Observes each stage of request processing without taking part in it - to trace, measure or log it |

For more on how the pipeline stages work, see [Plugin System](/plugins/) and [Request Processing Pipeline](/request-processing-pipeline/).
