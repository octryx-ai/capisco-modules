package ai.octryx.capisco.modules.mlflow;

import ai.octryx.capisco.moduleapi.connector.Connector;
import ai.octryx.capisco.moduleapi.connector.ConnectorHost;
import ai.octryx.capisco.moduleapi.connector.ConnectorProvider;

import java.util.List;

/** Contributes the {@code mlflow} connector type. */
public class MlflowConnectorProvider implements ConnectorProvider {
    @Override
    public List<Connector> connectors(ConnectorHost host) {
        return List.of(new MlflowConnector(host));
    }
}
