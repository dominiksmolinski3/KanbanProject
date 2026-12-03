package pl.myproject.kanbanproject2.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class BackendProbeRuleTest {
    private static final Path NSG = Path.of("..", "terraform", "modules", "vnet", "nsg.tf");

    @Test
    @DisplayName("the backend NSG admits the Azure load balancer on 30000-32767, which the Container Apps environment's probes need")
    void theBackendAdmitsLoadBalancerProbes() throws IOException {
        String source = Files.readString(NSG, StandardCharsets.UTF_8);
        int start = source.indexOf("resource \"azurerm_network_security_group\" \"backend\"");
        assertThat(start).isNotNegative();
        int end = source.indexOf("resource \"azurerm_network_security_group\"", start + 1);
        String backend = source.substring(start, end);

        assertThat(backend)
                .as("without this rule the platform's health probes are dropped by the 4096 deny "
                        + "and the environment's ingress reports every replica unhealthy")
                .containsPattern("source_address_prefix\s*=\s*\"AzureLoadBalancer\"")
                .containsPattern("destination_port_range\s*=\s*\"30000-32767\"");
    }
}
