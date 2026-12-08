package ai.octryx.capisco.modules.tempo;

import ai.octryx.capisco.moduleapi.connector.Connector;
import ai.octryx.capisco.moduleapi.connector.ConnectorHost;
import ai.octryx.capisco.moduleapi.connector.ConnectorProvider;

import java.util.List;

/**
 * Entry point of the module: Capisco finds this class through
 * {@code META-INF/services/ai.octryx.capisco.moduleapi.connector.ConnectorProvider} and registers the connector type
 * {@code tempo}. An administrator then registers a target of that type on a service connection to Tempo.
 */
public class TempoConnectorProvider implements ConnectorProvider {

    @Override
    public List<Connector> connectors(ConnectorHost host) {
        return List.of(new TempoConnector(host));
    }
}
