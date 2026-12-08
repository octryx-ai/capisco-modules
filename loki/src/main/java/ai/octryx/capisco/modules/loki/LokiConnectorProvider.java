package ai.octryx.capisco.modules.loki;

import ai.octryx.capisco.moduleapi.connector.Connector;
import ai.octryx.capisco.moduleapi.connector.ConnectorHost;
import ai.octryx.capisco.moduleapi.connector.ConnectorProvider;

import java.util.List;

/**
 * Entry point of the module: Capisco finds this class through
 * {@code META-INF/services/ai.octryx.capisco.moduleapi.connector.ConnectorProvider} and registers the connector type
 * {@code loki}. An administrator then registers a target of that type on a service connection to Loki.
 */
public class LokiConnectorProvider implements ConnectorProvider {

    @Override
    public List<Connector> connectors(ConnectorHost host) {
        return List.of(new LokiConnector(host));
    }
}
