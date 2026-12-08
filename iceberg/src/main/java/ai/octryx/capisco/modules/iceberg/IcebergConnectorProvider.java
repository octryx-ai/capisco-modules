package ai.octryx.capisco.modules.iceberg;

import ai.octryx.capisco.moduleapi.connector.Connector;
import ai.octryx.capisco.moduleapi.connector.ConnectorHost;
import ai.octryx.capisco.moduleapi.connector.ConnectorProvider;

import java.util.List;

/** Contributes the {@code iceberg} connector type. */
public class IcebergConnectorProvider implements ConnectorProvider {
    @Override
    public List<Connector> connectors(ConnectorHost host) {
        return List.of(new IcebergConnector(host));
    }
}
