package ai.octryx.capisco.modules.airflow;

import ai.octryx.capisco.moduleapi.connector.Connector;
import ai.octryx.capisco.moduleapi.connector.ConnectorHost;
import ai.octryx.capisco.moduleapi.connector.ConnectorProvider;

import java.util.List;

/** Contributes the {@code airflow} connector type. */
public class AirflowConnectorProvider implements ConnectorProvider {
    @Override
    public List<Connector> connectors(ConnectorHost host) {
        return List.of(new AirflowConnector());
    }
}
