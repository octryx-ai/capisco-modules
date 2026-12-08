package ai.octryx.capisco.modules.jupyterhub;

import ai.octryx.capisco.moduleapi.connector.Connector;
import ai.octryx.capisco.moduleapi.connector.ConnectorHost;
import ai.octryx.capisco.moduleapi.connector.ConnectorProvider;

import java.util.List;

/** Contributes the {@code jupyterhub} connector type. */
public class JupyterHubConnectorProvider implements ConnectorProvider {
    @Override
    public List<Connector> connectors(ConnectorHost host) {
        return List.of(new JupyterHubConnector(host));
    }
}
