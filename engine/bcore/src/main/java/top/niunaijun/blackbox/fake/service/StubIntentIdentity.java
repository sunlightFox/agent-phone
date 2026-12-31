package top.niunaijun.blackbox.fake.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Deterministic identity for a host stub-service intent.
 *
 * Guests routinely bind the same service twice with the same connection
 * (e.g. a child-process launcher binding once to create the process and
 * again to adjust binding priority). On a native install both binds carry
 * an identical intent, so the system deduplicates them into one binding
 * and delivers onServiceConnected exactly once. If the stub intent gets a
 * fresh random action per bind, the system instead sees two distinct
 * services: it delivers connected twice to the same connection, and the
 * guest's teardown of the "duplicate" unbinds both bindings, destroying
 * the service (and, for child-process services, exiting the child).
 *
 * The stub action must therefore be a pure function of the guest service
 * identity: same guest service -> same action (system dedup, native
 * parity); different guest service/process/user -> different action (the
 * stub process can host several guest services behind one component).
 * Intent extras are deliberately excluded, matching Intent.filterEquals.
 */
public final class StubIntentIdentity {

    private StubIntentIdentity() {
    }

    public static String stubAction(int userId, String servicePackage,
                                    String serviceName, String processName,
                                    String targetAction, String targetData,
                                    String targetType,
                                    List<String> targetCategories) {
        StringBuilder key = new StringBuilder();
        append(key, Integer.toString(userId));
        append(key, servicePackage);
        append(key, serviceName);
        append(key, processName);
        append(key, targetAction);
        append(key, targetData);
        append(key, targetType);
        List<String> categories = targetCategories == null
                ? Collections.emptyList() : new ArrayList<>(targetCategories);
        Collections.sort(categories);
        for (String category : categories) append(key, category);
        return "dev.agentphone.stub." + sha256Hex(key.toString());
    }

    private static void append(StringBuilder key, String value) {
        // Length-prefixed so field boundaries can never collide.
        if (value == null) {
            key.append("-1:");
        } else {
            key.append(value.length()).append(':').append(value);
        }
        key.append('|');
    }

    private static String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 is guaranteed on Android/JVM; fall back to a stable hash.
            return Integer.toHexString(value.hashCode());
        }
    }
}
