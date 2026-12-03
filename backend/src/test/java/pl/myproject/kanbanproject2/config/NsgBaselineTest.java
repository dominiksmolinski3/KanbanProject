package pl.myproject.kanbanproject2.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class NsgBaselineTest {
    private static final Path NSG = Path.of("..", "terraform", "modules", "vnet", "nsg.tf");
    private static final Pattern NSG_RESOURCE =
            Pattern.compile("resource\\s+\"azurerm_network_security_group\"\\s+\"(\\w+)\"\\s*\\{");
    private static final Pattern RULE = Pattern.compile("security_rule\\s*\\{([^}]*)}");
    private static final String WILDCARD = "\"(\\*|0\\.0\\.0\\.0/0|Any)\"";

    @Test
    @DisplayName("control: all six subnets' NSGs are found")
    void theMatcherFindsEverySubnetNsg() throws IOException {
        assertThat(nsgs().keySet())
                .containsExactlyInAnyOrder("backend", "db", "private_endpoints", "storage", "redis", "monitoring");
    }

    @Test
    @DisplayName("every NSG ends in a deny of inbound VirtualNetwork traffic at priority 4096")
    void everyNsgDeniesTheVnet() throws IOException {
        nsgs().forEach((name, body) -> assertThat(rules(body))
                .as("nsg %s must deny VirtualNetwork inbound, or Azure's AllowVnetInBound lets any subnet reach it", name)
                .anyMatch(rule -> has(rule, "access", "\"Deny\"")
                        && has(rule, "direction", "\"Inbound\"")
                        && has(rule, "priority", "4096")
                        && has(rule, "source_address_prefix", "\"VirtualNetwork\"")
                        && has(rule, "destination_address_prefix", "\"\\*\"")
                        && has(rule, "destination_port_range", "\"\\*\"")));
    }

    @Test
    @DisplayName("no inbound allow rule takes its source or destination from a wildcard")
    void noAllowRuleIsAWildcard() throws IOException {
        nsgs().forEach((name, body) -> {
            for (String rule : inboundAllows(body)) {
                assertThat(rule)
                        .as("nsg %s has an inbound allow rule open to every source or destination:%n%s", name, rule)
                        .doesNotContainPattern("source_address_prefix\\s*=\\s*" + WILDCARD)
                        .doesNotContainPattern("destination_address_prefix\\s*=\\s*" + WILDCARD);
            }
        });
    }

    @Test
    @DisplayName("an allow rule on every port is only for traffic inside one subnet")
    void allPortsOnlyWithinASubnet() throws IOException {
        nsgs().forEach((name, body) -> {
            for (String rule : inboundAllows(body)) {
                if (!has(rule, "destination_port_range", "\"\\*\"")) continue;
                Matcher source = Pattern.compile("source_address_prefix\\s*=\\s*(local\\.\\w+)").matcher(rule);
                Matcher destination = Pattern.compile("destination_address_prefix\\s*=\\s*(local\\.\\w+)").matcher(rule);
                assertThat(source.find() && destination.find() && source.group(1).equals(destination.group(1)))
                        .as("nsg %s allows every port from somewhere other than its own subnet:%n%s", name, rule)
                        .isTrue();
            }
        });
    }

    @Test
    @DisplayName("every NSG is attached to a subnet")
    void everyNsgIsAssociated() throws IOException {
        String source = read();
        for (String name : nsgs().keySet()) {
            assertThat(source)
                    .as("nsg %s is defined but never associated, so it filters nothing", name)
                    .containsPattern("network_security_group_id\\s*=\\s*azurerm_network_security_group\\." + name + "\\.id");
        }
    }

    private static boolean has(String rule, String key, String valueRegex) {
        return Pattern.compile("(?m)^\\s*" + key + "\\s*=\\s*" + valueRegex + "\\s*$").matcher(rule).find();
    }

    private static List<String> inboundAllows(String nsg) {
        return rules(nsg).stream()
                .filter(rule -> has(rule, "access", "\"Allow\"") && has(rule, "direction", "\"Inbound\""))
                .toList();
    }

    private static List<String> rules(String nsg) {
        List<String> rules = new ArrayList<>();
        Matcher rule = RULE.matcher(nsg);
        while (rule.find()) rules.add(rule.group(1));
        return rules;
    }

    private static Map<String, String> nsgs() throws IOException {
        String source = read();
        Map<String, String> result = new LinkedHashMap<>();
        Matcher header = NSG_RESOURCE.matcher(source);
        while (header.find()) {
            int depth = 1;
            int i = header.end();
            while (depth > 0) {
                char c = source.charAt(i++);
                if (c == '{') depth++;
                if (c == '}') depth--;
            }
            result.put(header.group(1), source.substring(header.end(), i));
        }
        return result;
    }

    private static String read() throws IOException {
        assertThat(NSG).exists();
        return Files.readString(NSG, StandardCharsets.UTF_8);
    }
}
