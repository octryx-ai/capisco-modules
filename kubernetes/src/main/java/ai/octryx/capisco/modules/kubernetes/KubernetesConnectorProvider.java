package ai.octryx.capisco.modules.kubernetes;

import ai.octryx.capisco.moduleapi.connector.Connector;
import ai.octryx.capisco.moduleapi.connector.ConnectorHost;
import ai.octryx.capisco.moduleapi.connector.ConnectorProvider;

import java.util.List;

/** Contributes the {@code kubernetes} connector type. */
public class KubernetesConnectorProvider implements ConnectorProvider {
    @Override
    public List<Connector> connectors(ConnectorHost host) {
        return List.of(new KubernetesConnector(host));
    }
}
