package dev.agentphone.app.tier;

// Tier2 Shizuku UserService: runs as shell uid (2000) after user pairing.
// exec returns "<exitCode>\n<combined output, truncated>".
interface IShellService {
    String exec(String command, int timeoutMs) = 1;
    // Shizuku requires the destroy transaction code below.
    void destroy() = 16777114;
}
