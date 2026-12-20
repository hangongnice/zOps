package com.aiops.ssh.guard;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.InputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Immutable built-in rules, validated in full before any command can be checked. */
public final class GuardRuleCatalog {
    public static final Set<String> REQUIRED_LISTS = Set.of(
        "protectedServices",
        "k8sCoreServices",
        "deniedArgs",
        "writeToFileArgs",
        "curlDeniedArgs",
        "iptablesWriteArgs",
        "firewallCmdWritePrefixes",
        "dmesgClearArgs",
        "dangerousExes",
        "wrapperExes",
        "systemctlIrreversibleVerbs",
        "findDestructiveArgs",
        "criticalPathPrefixes",
        "systemctlHarmfulVerbs",
        "dangerousEnv",
        "neverAllowedExes",
        "awkValueOpts",
        "ipReadSubs",
        "ipReadVerbs",
        "ipWriteVerbs",
        "ethtoolReadOpts",
        "ethtoolWriteOpts",
        "writeOExes",
        "gluedWriteOExes");
    private static final GuardRuleCatalog BUILTIN = loadResource("/guard/builtin-rules.yaml");
    public static final Set<String> PROTECTED_SERVICES = BUILTIN.set("protectedServices");
    public static final Set<String> K8S_CORE_SERVICES = BUILTIN.set("k8sCoreServices");
    static final Set<String> DENIED_ARGS = BUILTIN.set("deniedArgs");
    static final Set<String> WRITE_TO_FILE_ARGS = BUILTIN.set("writeToFileArgs");
    static final Set<String> CURL_DENIED_ARGS = BUILTIN.set("curlDeniedArgs");
    static final Set<String> IPTABLES_WRITE_ARGS = BUILTIN.set("iptablesWriteArgs");
    static final Set<String> FIREWALL_CMD_WRITE_PREFIXES = BUILTIN.set("firewallCmdWritePrefixes");
    static final Set<String> DMESG_CLEAR_ARGS = BUILTIN.set("dmesgClearArgs");
    static final Set<String> DANGEROUS_EXES = BUILTIN.set("dangerousExes");
    static final Set<String> WRAPPER_EXES = BUILTIN.set("wrapperExes");
    static final Set<String> SYSTEMCTL_IRREVERSIBLE_VERBS = BUILTIN.set("systemctlIrreversibleVerbs");
    static final Set<String> FIND_DESTRUCTIVE_ARGS = BUILTIN.set("findDestructiveArgs");
    static final List<String> CRITICAL_PATH_PREFIXES = BUILTIN.list("criticalPathPrefixes");
    static final Set<String> SYSTEMCTL_HARMFUL_VERBS = BUILTIN.set("systemctlHarmfulVerbs");
    static final Set<String> DANGEROUS_ENV = BUILTIN.set("dangerousEnv");
    static final Set<String> NEVER_ALLOWED_EXES = BUILTIN.set("neverAllowedExes");
    static final Set<String> AWK_VALUE_OPTS = BUILTIN.set("awkValueOpts");
    static final Set<String> IP_READ_SUBS = BUILTIN.set("ipReadSubs");
    static final Set<String> IP_READ_VERBS = BUILTIN.set("ipReadVerbs");
    static final Set<String> IP_WRITE_VERBS = BUILTIN.set("ipWriteVerbs");
    static final Set<String> ETHTOOL_READ_OPTS = BUILTIN.set("ethtoolReadOpts");
    static final Set<String> ETHTOOL_WRITE_OPTS = BUILTIN.set("ethtoolWriteOpts");
    static final Set<String> WRITE_O_EXES = BUILTIN.set("writeOExes");
    static final Set<String> GLUED_WRITE_O_EXES = BUILTIN.set("gluedWriteOExes");

    private final Map<String, List<String>> lists;
    private final Map<String, Set<String>> sets;

    private GuardRuleCatalog(Map<String, List<String>> lists) {
        this.lists = Map.copyOf(lists);
        Map<String, Set<String>> sets = new LinkedHashMap<>();
        lists.forEach((key, values) -> sets.put(key,
            Collections.unmodifiableSet(new LinkedHashSet<>(values))));
        this.sets = Map.copyOf(sets);
    }

    public static GuardRuleCatalog builtin() { return BUILTIN; }

    public static GuardRuleCatalog loadResource(String resource) {
        return load(GuardRuleCatalog.class.getResourceAsStream(resource));
    }

    /** Closes the supplied stream, including on validation failure. */
    public static GuardRuleCatalog load(InputStream input) {
        if (input == null) throw new IllegalStateException("Missing built-in guard rules resource");
        try (input) {
            LoaderOptions options = new LoaderOptions();
            options.setAllowDuplicateKeys(false);
            Object document = new Yaml(new SafeConstructor(options)).load(input);
            if (!(document instanceof Map<?, ?> mapping)) {
                throw new IllegalStateException("Built-in guard rules must be a YAML mapping");
            }
            Map<String, List<String>> lists = new LinkedHashMap<>();
            for (String key : REQUIRED_LISTS) {
                Object value = mapping.get(key);
                if (!(value instanceof List<?> values) || values.isEmpty()
                    || values.stream().anyMatch(v -> !(v instanceof String s) || s.isBlank())) {
                    throw new IllegalStateException("Missing, empty or invalid built-in guard list: " + key);
                }
                lists.put(key, values.stream().map(String.class::cast).toList());
            }
            return new GuardRuleCatalog(lists);
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("Cannot load built-in guard rules", e);
        }
    }

    public Set<String> set(String key) {
        Set<String> values = sets.get(key);
        if (values == null) throw new IllegalArgumentException("Unknown guard list: " + key);
        return values;
    }

    public List<String> list(String key) {
        List<String> values = lists.get(key);
        if (values == null) throw new IllegalArgumentException("Unknown guard list: " + key);
        return values;
    }
}
