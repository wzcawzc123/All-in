package com.gaeul.allin;

public class RecoveryPolicyTest {
    private static void expect(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
    public static void main(String[] args) {
        RecoveryPolicy p = new RecoveryPolicy();
        p.probeFailed(); p.probeFailed();
        expect(!p.mayRecover(1000), "two failures cannot recover");
        p.probeSucceeded(); p.probeFailed(); p.probeFailed();
        expect(!p.mayRecover(1000), "success resets failures");
        p.probeFailed();
        expect(p.mayRecover(1000), "third consecutive failure permits recovery");
        // A busy gate does not call recoveryStarted: it must remain eligible when idle.
        expect(p.mayRecover(2000), "busy gate must not start cooldown");
        p.recoveryStarted(2000);
        expect(!p.mayRecover(121999), "cooldown enforced");
        expect(p.mayRecover(122000), "cooldown expires");
        long now = 500000;
        for (long delay : new long[] {2000, 10000, 30000, 120000, 120000}) {
            expect(p.mayStart(now), "start initially eligible");
            expect(p.startFailed(now) == delay, "failure backoff");
            expect(!p.mayStart(now + delay - 1), "early retry blocked");
            now += delay;
        }
        p.startSucceeded();
        expect(p.mayStart(0), "success clears backoff");
        expect(p.startFailed(0) == 2000, "success resets failure count");
        // Manual start resets even max 120s backoff immediately.
        for (int i = 0; i < 4; i++) p.startFailed(10000);
        expect(!p.mayStart(10000 + 60000), "backoff blocks automatic retry");
        p.resetStartBackoff();
        expect(p.mayStart(10000), "manual reset unblocks start immediately");
        expect(p.startFailed(10000) == 2000, "manual reset restores initial backoff step");

        // Startup diagnostic classification (port conflict vs FGS restriction vs healthy)
        expect("BindException".equals(GatewayService.classifyError(new java.net.BindException("bind failed"))), "direct BindException");
        expect("BindException".equals(GatewayService.classifyError(new RuntimeException("wrap", new java.io.IOException("EADDRINUSE")))), "wrapped EADDRINUSE");
        com.gaeul.allin.json.JSONObject dBind = GatewayService.buildDiagnostic(false, true, true, "startFailed", "BindException", 0);
        expect(dBind.optBoolean("portConflict") && dBind.optString("message").contains("3425"), "BindException reports 3425 conflict");
        com.gaeul.allin.json.JSONObject dHijack = GatewayService.buildDiagnostic(false, true, true, "portConflict", "HttpStatus", 403);
        expect(dHijack.optBoolean("portConflict") && dHijack.optString("message").contains("Magpie"), "HTTP 403 on /api/health reports port conflict");
        com.gaeul.allin.json.JSONObject dId = GatewayService.buildDiagnostic(false, true, true, "portConflict", "IdentityMismatch", 200);
        expect(dId.optBoolean("portConflict"), "IdentityMismatch reports port conflict");
        com.gaeul.allin.json.JSONObject dFg = GatewayService.buildDiagnostic(false, true, false, "foregroundStartFailed", "ForegroundServiceStartNotAllowedException", 0);
        expect(dFg.optBoolean("fgRestricted") && !dFg.optBoolean("portConflict") && dFg.optString("message").contains("ForegroundServiceStartNotAllowedException"), "FGS restriction reported cleanly");
        com.gaeul.allin.json.JSONObject dOk = GatewayService.buildDiagnostic(true, true, true, "healthy", "", 200);
        expect(dOk.optBoolean("running") && dOk.optString("message").isEmpty(), "healthy has empty error message");
        com.gaeul.allin.json.JSONObject dSub = GatewayService.buildDiagnostic(false, true, true, "starting:bind", "", 0);
        expect(!dSub.optBoolean("portConflict") && dSub.optString("message").contains("starting:bind"), "starting sub-step surfaced cleanly");
        System.out.println("RecoveryPolicyTest passed");
    }
}
