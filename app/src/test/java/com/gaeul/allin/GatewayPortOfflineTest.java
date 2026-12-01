package com.gaeul.allin;

import com.gaeul.allin.json.JSONObject;
import fi.iki.elonen.NanoHTTPD;

import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;

/**
 * Verifies GatewayPort validation, dual-layer occupancy probing (wildcard + loopback SO_REUSEADDR hijack),
 * free-port suggestion, dynamic LocalBridge/HealthProbe port wiring, and dynamic port diagnostics.
 */
public final class GatewayPortOfflineTest {
    private static int checks;

    private static void check(boolean ok, String why) {
        checks++;
        if (!ok) throw new AssertionError(why);
    }

    public static void main(String[] args) throws Exception {
        try {
            // 1) Range validation & parseOrDefault
            check(!GatewayPort.isValid(0), "port 0 invalid");
            check(!GatewayPort.isValid(80), "privileged port 80 invalid");
            check(!GatewayPort.isValid(1023), "port 1023 invalid");
            check(GatewayPort.isValid(1024), "port 1024 valid");
            check(GatewayPort.isValid(3425), "default 3425 valid");
            check(GatewayPort.isValid(65535), "port 65535 valid");
            check(!GatewayPort.isValid(65536), "port 65536 invalid");
            check(GatewayPort.parseOrDefault(-1) == 3425, "negative falls back to 3425");
            check(GatewayPort.parseOrDefault(3426) == 3426, "valid custom port preserved");

            // 2) Wildcard occupancy detection (0.0.0.0:p)
            try (ServerSocket wild = new ServerSocket()) {
                wild.setReuseAddress(true);
                wild.bind(new InetSocketAddress("0.0.0.0", 0));
                int p = wild.getLocalPort();
                check(!GatewayPort.isPortAvailable(p), "wildcard-bound port must report unavailable: " + p);
                int suggested = GatewayPort.suggestAvailablePort(p);
                check(suggested != p && GatewayPort.isValid(suggested) && GatewayPort.isPortAvailable(suggested),
                        "suggested port must skip occupied " + p + ", got " + suggested);
            }

            // 3) Loopback-only occupancy detection (127.0.0.1:p — simulates Magpie SO_REUSEADDR hijacking!)
            try (ServerSocket loopback = new ServerSocket()) {
                loopback.setReuseAddress(true);
                loopback.bind(new InetSocketAddress("127.0.0.1", 0));
                int p = loopback.getLocalPort();
                check(!GatewayPort.isPortAvailable(p), "loopback-bound port must report unavailable (SO_REUSEADDR guard): " + p);
            }

            // The gateway initiates close, retaining TCP state on the old listener port.
            int retiredPort;
            try (ServerSocket retired = new ServerSocket()) {
                retired.setReuseAddress(true);
                retired.bind(new InetSocketAddress("0.0.0.0", 0));
                retiredPort = retired.getLocalPort();
                try (Socket client = new Socket("127.0.0.1", retiredPort)) {
                    try (Socket accepted = retired.accept()) {
                        accepted.shutdownOutput();
                        check(client.getInputStream().read() == -1, "old gateway initiated connection close");
                    }
                }
            }
            check(GatewayPort.isPortAvailable(retiredPort), "recently retired gateway port can be immediately restored");

            // 4) Dynamic port wiring across GatewayPort -> LocalBridge.port() & HealthProbe.probe(expectedInstance)
            final String instanceId = "custom-port-instance-test";
            NanoHTTPD mockGw = new NanoHTTPD("127.0.0.1", 0) {
                @Override public Response serve(IHTTPSession session) {
                    if ("/api/health".equals(session.getUri())) {
                        return newFixedLengthResponse(Response.Status.OK, "application/json",
                                "{\"ok\":true,\"service\":\"com.gaeul.allin\",\"instance\":\"" + instanceId + "\"}");
                    }
                    return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "not found");
                }
            };
            mockGw.start(5000, true);
            try {
                int customPort = mockGw.getListeningPort();
                GatewayPort.setForTests(customPort);
                check(LocalBridge.port() == customPort, "LocalBridge.port() must follow GatewayPort: " + LocalBridge.port());
                check(LocalBridge.isGatewayUp(), "LocalBridge.isGatewayUp() must connect to custom port " + customPort);
                HealthProbe.Result okRes = HealthProbe.probe(instanceId);
                check(okRes.ok && okRes.code == 200, "HealthProbe default overload must probe custom port: " + okRes.error);
                HealthProbe.Result mismatch = HealthProbe.probe("wrong-instance");
                check(!mismatch.ok && "IdentityMismatch".equals(mismatch.error), "HealthProbe detects IdentityMismatch on custom port");
            } finally {
                mockGw.stop();
                GatewayPort.setForTests(GatewayPort.DEFAULT_PORT);
            }

            // 5) Dynamic port diagnostic messaging
            JSONObject dCustom = GatewayService.buildDiagnostic(false, true, true, "portConflict", "BindException", 0, 3426);
            check(dCustom.optInt("port") == 3426 && dCustom.optInt("defaultPort") == 3425, "diagnostic echoes custom port");
            check(dCustom.optBoolean("portConflict") && dCustom.optString("message").contains("3426"),
                    "diagnostic message names conflicted custom port: " + dCustom.optString("message"));

            System.out.println("GatewayPortOfflineTest PASS checks=" + checks);
        } finally {
            GatewayPort.setForTests(GatewayPort.DEFAULT_PORT);
        }
    }
}
