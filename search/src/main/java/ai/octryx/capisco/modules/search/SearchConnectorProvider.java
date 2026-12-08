package ai.octryx.capisco.modules.search;

import ai.octryx.capisco.moduleapi.connector.Connector;
import ai.octryx.capisco.moduleapi.connector.ConnectorHost;
import ai.octryx.capisco.moduleapi.connector.ConnectorProvider;

import java.util.List;

/**
 * Entry point of the module: Capisco finds this class through
 * {@code META-INF/services/ai.octryx.capisco.moduleapi.connector.ConnectorProvider} and registers the connector type
 * {@code search}. An administrator then registers a target of that type on a service connection to Elasticsearch or OpenSearch.
 */
public class SearchConnectorProvider implements ConnectorProvider {

    @Override
    public List<Connector> connectors(ConnectorHost host) {
        return List.of(new SearchConnector(host));
    }
}
