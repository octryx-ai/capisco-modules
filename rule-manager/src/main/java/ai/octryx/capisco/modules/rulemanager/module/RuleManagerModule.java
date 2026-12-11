package ai.octryx.capisco.modules.rulemanager.module;

import ai.octryx.capisco.moduleapi.CapiscoModuleDescriptor;
import ai.octryx.capisco.moduleapi.ModuleDataSourceNeed;
import ai.octryx.capisco.moduleapi.ModuleMenuItem;

import java.util.List;

/**
 * Generic Rule Management module for Capisco.
 *
 * <p>Manages reusable templates and variable catalogues, tenant-scoped rule sets,
 * drafts, four-eyes publication workflows, wildcard-capable value lists, single-record
 * debugging, regression test cases, and runtime snapshots for external decision engines.
 */
public class RuleManagerModule implements CapiscoModuleDescriptor {

    /** Optional read-only dataset holding historical records/events for replay and debugging. */
    public static final String EVENT_DATA = "rule-manager-events";

    /** Optional read-only dataset whose columns a template can introspect into input variables. */
    public static final String COLUMN_DATA = "rule-manager-columns";

    @Override
    public String getId() {
        return "rule-manager";
    }

    @Override
    public String getName() {
        return "Rule Management";
    }

    @Override
    public String getVersion() {
        return "1.0.0";
    }

    @Override
    public String getDescription() {
        return "Author, simulate, debug, and publish ordered decision rule sets and managed "
                + "wildcard lists with versioning and four-eyes governance.";
    }

    @Override
    public String getIcon() {
        return "Scale";
    }

    @Override
    public String getColor() {
        return "#2563eb";
    }

    @Override
    public String getStartPath() {
        return "/rule-manager";
    }

    @Override
    public String getUiBundlePath() {
        return "/module-ui/rule-manager/bundle.js";
    }

    @Override
    public List<ModuleDataSourceNeed> getDataSourceNeeds() {
        return List.of(
                new ModuleDataSourceNeed(
                        EVENT_DATA,
                        "Optional read-only dataset of historical events or records whose columns match "
                                + "template variables. Enables traffic replay simulation and record-by-id debugging."),
                new ModuleDataSourceNeed(
                        COLUMN_DATA,
                        "Optional read-only dataset used by templates to discover column names and types "
                                + "automatically when building a variable catalogue."));
    }

    /**
     * Module Spring context configuration classes (discovered by Capisco Core when module contexts are enabled).
     * Intentionally omits {@code @Override} so the module compiles cleanly against both released and upcoming
     * {@code capisco-module-api} versions.
     */
    public List<String> getContextConfigurations() {
        return List.of(RuleManagerContext.class.getName());
    }

    @Override
    public List<String> getApiPathPrefixes() {
        return List.of("/api/rule-manager");
    }

    @Override
    public List<String> getMachineApiPathPrefixes() {
        return List.of("/api/rule-manager/runtime");
    }

    @Override
    public List<String> getDefaultRoles() {
        return List.of("ADMIN");
    }

    @Override
    public List<ModuleMenuItem> getMenuItems() {
        return List.of(
                new ModuleMenuItem("Rule Sets", "/rule-manager/rule-sets", "ListOrdered"),
                new ModuleMenuItem("Templates", "/rule-manager/templates", "LayoutTemplate"),
                new ModuleMenuItem("Lists", "/rule-manager/lists", "List"),
                new ModuleMenuItem("Publications", "/rule-manager/publications", "History"),
                new ModuleMenuItem("Guide", "/rule-manager/help", "BookOpen"));
    }
}
