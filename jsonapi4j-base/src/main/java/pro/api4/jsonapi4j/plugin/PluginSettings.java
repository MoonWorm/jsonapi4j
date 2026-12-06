package pro.api4.jsonapi4j.plugin;

import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;

/**
 * Bundles together what a processor needs to run one {@link JsonApi4jPlugin} for an operation: the plugin instance
 * itself and the plugin-specific metadata extracted for that operation. The operation itself is configured on the
 * processor, once for all its plugins.
 * <p>
 * Instances are built by the framework per (plugin, operation) pair at request time and are
 * not intended to be constructed by application code.
 *
 * @see JsonApi4jPlugin
 * @see JsonApiPluginInfo
 */
@Builder
@Getter
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class PluginSettings {

    /** The plugin instance that these settings belong to. */
    private final JsonApi4jPlugin plugin;

    /** Pre-extracted plugin-specific info objects for the current operation, resource, and relationship. */
    private final JsonApiPluginInfo info;

}
