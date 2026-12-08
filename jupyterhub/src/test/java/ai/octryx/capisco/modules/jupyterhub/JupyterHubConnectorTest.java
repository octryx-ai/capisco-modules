package ai.octryx.capisco.modules.jupyterhub;

import ai.octryx.capisco.moduleapi.connector.ConnectorCall;
import ai.octryx.capisco.moduleapi.connector.ConnectorException;
import ai.octryx.capisco.moduleapi.connector.ConnectorOperation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class JupyterHubConnectorTest extends StandIn {

    private final JupyterHubConnector hub = new JupyterHubConnector(List.of("small", "large"));

    private ConnectorOperation op(String id) {
        return hub.operations(target()).stream().filter(o -> o.id().equals(id)).findFirst().orElseThrow();
    }

    @Test
    void listsServersWithStatusProfileAndPod() {
        answer("GET /hub/api/users?state=active&limit=500", 200, """
                [{"name":"ana","servers":{
                  "":{"ready":true,"pending":null,"url":"/user/ana/","started":"2026-12-08T10:00:00Z","last_activity":"2026-12-08T10:05:00Z",
                      "user_options":{"profile":"large"},"state":{"pod_name":"jupyter-ana"}},
                  "gpu":{"ready":false,"pending":"spawn","url":"/user/ana/gpu/","started":null,"last_activity":null,"user_options":{},"state":{}}}}]""");
        var rows = op("servers").read(new ConnectorCall(target(), Map.of(), 100)).rows();
        assertEquals(2, rows.size());
        assertEquals("ready", rows.get(0).get("status"));
        assertEquals("large", rows.get(0).get("profile"));
        assertEquals("jupyter-ana", rows.get(0).get("pod"));
        assertEquals("spawn", rows.get(1).get("status"));
        assertNull(rows.get(1).get("started"));
    }

    @Test
    void startCreatesTheUserAndSendsTheProfile() {
        answer("POST /hub/api/users/bo", 201, "{\"name\":\"bo\"}");
        answer("POST /hub/api/users/bo/servers/analysis", 202, "");
        var out = op("start").write(new ConnectorCall(target(), Map.of("user", "bo", "server", "analysis", "profile", "large"), 1));
        assertEquals("starting", out.get("status"));
        assertEquals(List.of("GET /hub/api/users/bo", "POST /hub/api/users/bo", "POST /hub/api/users/bo/servers/analysis"), requests);
        assertEquals("{\"profile\":\"large\"}", bodies.get(2));
    }

    @Test
    void startOfARunningServerIsNoError() {
        answer("GET /hub/api/users/bo", 200, "{\"name\":\"bo\"}");
        answer("POST /hub/api/users/bo/server", 400, "{\"message\":\"bo is already running\"}");
        assertEquals("running", op("start").write(new ConnectorCall(target(), Map.of("user", "bo"), 1)).get("status"));
    }

    @Test
    void refusesUnsafeNamesBeforeCallingTheHub() {
        var bad = assertThrows(ConnectorException.class,
                () -> op("start").write(new ConnectorCall(target(), Map.of("user", "../admin"), 1)));
        assertEquals("invalidParams", bad.code());
        assertThrows(ConnectorException.class,
                () -> op("stop").write(new ConnectorCall(target(), Map.of("user", "bo", "server", "a/b"), 1)));
        assertTrue(requests.isEmpty());
    }

    @Test
    void stopAndARefusedToken() {
        answer("DELETE /hub/api/users/bo/server", 202, "");
        assertEquals("stopping", op("stop").write(new ConnectorCall(target(), Map.of("user", "bo"), 1)).get("status"));
        answer("GET /hub/api/users?state=active&limit=500", 403, "{\"message\":\"Forbidden\"}");
        var denied = assertThrows(ConnectorException.class, () -> op("servers").read(new ConnectorCall(target(), Map.of(), 10)));
        assertEquals("upstreamDenied", denied.code());
    }

    @Test
    void openGivesTheCallerTheirOwnLabWithATokenForOnlyTheirServer() {
        answer("GET /hub/api/users/ana", 200, "{\"name\":\"ana\",\"servers\":{\"\":{\"ready\":true}}}");
        answer("POST /hub/api/users/ana/tokens", 201, "{\"token\":\"t0k3n\"}");
        var out = op("open").write(new ConnectorCall(target(), Map.of(), 1, false, "ana"));
        assertEquals("/notebooks/hub/capisco-login?ticket=t0k3n", out.get("url"));
        assertTrue(bodies.get(1).contains("\"scopes\":[\"access:servers!server=ana/\"]"), bodies.get(1));
        assertTrue(bodies.get(1).contains("\"expires_in\":120"), bodies.get(1));
        assertTrue(bodies.get(1).contains("\"note\":\"capisco-login\""), bodies.get(1));
    }

    @Test
    void openStartsAStoppedServerWithTheChosenProfileAndWaitsForIt() {
        var hub = new JupyterHubConnector(List.of("standard", "large"), "/notebooks", "standard", 10);
        var open = hub.operations(target()).stream().filter(o -> o.id().equals("open")).findFirst().orElseThrow();
        answers("GET /hub/api/users/bo", "{\"name\":\"bo\",\"servers\":{}}", "{\"name\":\"bo\",\"servers\":{\"\":{\"ready\":true}}}");
        answer("POST /hub/api/users/bo/server", 202, "");
        answer("POST /hub/api/users/bo/tokens", 201, "{\"token\":\"x\"}");
        var out = open.write(new ConnectorCall(target(), Map.of("profile", "large"), 1, false, "bo"));
        assertEquals("/notebooks/hub/capisco-login?ticket=x", out.get("url"));
        assertEquals("{\"profile\":\"large\"}", bodies.get(requests.indexOf("POST /hub/api/users/bo/server")));
    }

    @Test
    void openWithoutASignedInUserIsRefusedBeforeTheHubIsAsked() {
        var refused = assertThrows(ConnectorException.class, () -> op("open").write(new ConnectorCall(target(), Map.of("user", "ana"), 1)));
        assertEquals("noUser", refused.code());
        assertTrue(requests.isEmpty());
    }

    @Test
    void openWithAnotherProfileRestartsTheRunningServer() {
        var hub = new JupyterHubConnector(List.of("standard", "large"), "/notebooks", "standard", 10);
        var open = hub.operations(target()).stream().filter(o -> o.id().equals("open")).findFirst().orElseThrow();
        answers("GET /hub/api/users/bo",
                "{\"name\":\"bo\",\"servers\":{\"\":{\"ready\":true,\"user_options\":{\"profile\":\"standard\"}}}}",
                "{\"name\":\"bo\",\"servers\":{}}",
                "{\"name\":\"bo\",\"servers\":{\"\":{\"ready\":true,\"user_options\":{\"profile\":\"large\"}}}}");
        answer("DELETE /hub/api/users/bo/server", 202, "");
        answer("POST /hub/api/users/bo/server", 202, "");
        answer("POST /hub/api/users/bo/tokens", 201, "{\"token\":\"x\"}");
        open.write(new ConnectorCall(target(), Map.of("profile", "large"), 1, false, "bo"));
        assertTrue(requests.contains("DELETE /hub/api/users/bo/server"), requests.toString());
        assertEquals("{\"profile\":\"large\"}", bodies.get(requests.indexOf("POST /hub/api/users/bo/server")));
    }

    @Test
    void myServerIsTheCallersOwn() {
        answer("GET /hub/api/users/ana", 200, "{\"name\":\"ana\",\"servers\":{\"\":{\"ready\":true,\"user_options\":{\"profile\":\"large\"}}}}");
        var row = op("mine").read(new ConnectorCall(target(), Map.of(), 1, false, "ana")).rows().get(0);
        assertEquals("ready", row.get("status"));
        assertEquals("large", row.get("profile"));
        answer("GET /hub/api/users/neu", 404, "{}");
        assertEquals("stopped", op("mine").read(new ConnectorCall(target(), Map.of(), 1, false, "neu")).rows().get(0).get("status"));
    }
}
